#include <jni.h>
#include <libusb.h>
#include <fcntl.h>
#include <unistd.h>

#include "usb_pcm_policy.h"

#include <array>
#include <chrono>
#include <condition_variable>
#include <limits>
#include <memory>
#include <mutex>
#include <thread>

namespace {
using namespace std::chrono;
using wavtape::usb::PacketCadence;
using wavtape::usb::PcmRing;

constexpr unsigned kControlTimeoutMs = 120;
constexpr unsigned kTransferTimeoutMs = 300;
constexpr int kAudioSlots = 3;
constexpr int kMaxPackets = 16;

void require(bool condition) {
    if (!condition) throw std::runtime_error("Unsupported or unavailable USB audio");
}

struct UsbConfig {
    int stream;
    int alternate;
    int output;
    int feedback;
    int version;
    int clock;
    int control;
    int rate;
    int frameBytes;
    int packetBytes;
    int interval;
    int feedbackInterval;
    int feature;

    bool uac2() const { return version == 2; }
    unsigned clockIndex() const { return uac2() ? (clock << 8) | control : output; }
    unsigned volumeIndex() const { return (feature << 8) | control; }

    bool valid() const {
        const auto id = [](int value) { return value >= 0 && value <= 255; };
        const auto endpoint = [](int value) { return (value & 0x0f) != 0 && (value & ~0x8f) == 0; };
        return id(stream) && id(control) && id(alternate) && alternate > 0 && stream != control &&
            endpoint(output) && output < 128 && (feedback == 0 || (endpoint(feedback) && feedback >= 128)) &&
            (version == 1 || version == 2) && id(clock) && (!uac2() || clock > 0) &&
            rate >= 8000 && rate <= 768000 && frameBytes >= 2 && frameBytes <= 128 &&
            packetBytes >= frameBytes && packetBytes <= 3072 && interval >= 1 && interval <= 4 &&
            (feedback == 0 ? feedbackInterval == 0 : feedbackInterval >= 1 && feedbackInterval <= 12) &&
            id(feature) && feature > 0;
    }
};

uint32_t readUnsigned(const uint8_t* bytes, unsigned count) {
    uint32_t result = 0;
    for (unsigned i = 0; i < count; ++i) result |= static_cast<uint32_t>(bytes[i]) << (i * 8);
    return result;
}

int readVolume(const uint8_t* bytes) {
    const auto word = readUnsigned(bytes, 2);
    return word & 0x8000u ? static_cast<int>(word) - 65536 : static_cast<int>(word);
}

class Device {
public:
    explicit Device(UsbConfig config) : cfg(config) {}
    Device(const Device&) = delete;
    Device& operator=(const Device&) = delete;

    ~Device() {
        if (handle) {
            if (streamClaimed) {
                if (!cfg.uac2()) restoreClock();
                libusb_set_interface_alt_setting(handle, cfg.stream, 0);
                if (cfg.uac2()) restoreClock();
            }
            if (volumeChanged && controlClaimed) {
                // Keep the verified attenuation on returning the device to
                // Android. Restoring a louder level could blast the next route.
                readBackSafeVolume();
                if (safeVolumeKnown_) writeMute(originalMute_ || softwareMuted_);
            }
            if (streamClaimed) libusb_release_interface(handle, cfg.stream);
            if (controlClaimed) libusb_release_interface(handle, cfg.control);
            libusb_close(handle);
        }
        if (context) libusb_exit(context);
        if (fd_ >= 0) close(fd_);
    }

    void open(int fd) {
        fd_ = fcntl(fd, F_DUPFD_CLOEXEC, 0);
        require(fd_ >= 0);
        libusb_init_option option{};
        option.option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY;
        require(libusb_init_context(&context, &option, 1) == LIBUSB_SUCCESS);
        require(libusb_wrap_sys_device(context, fd_, &handle) == LIBUSB_SUCCESS);
        const auto speed = libusb_get_device_speed(libusb_get_device(handle));
        require(speed == LIBUSB_SPEED_FULL || speed == LIBUSB_SPEED_HIGH);
        highSpeed = speed == LIBUSB_SPEED_HIGH;
        periodMicros = (highSpeed ? 125 : 1000) << (cfg.interval - 1);
        if (cfg.feedback) require(((highSpeed ? 125 : 1000) << (cfg.feedbackInterval - 1)) <= 256000);
        verifyDescriptors();
        const int detach = libusb_set_auto_detach_kernel_driver(handle, 1);
        require(detach == LIBUSB_SUCCESS || detach == LIBUSB_ERROR_NOT_SUPPORTED);
        require(libusb_claim_interface(handle, cfg.control) == LIBUSB_SUCCESS);
        controlClaimed = true;
        require(libusb_claim_interface(handle, cfg.stream) == LIBUSB_SUCCESS);
        streamClaimed = true;

        require(libusb_set_interface_alt_setting(handle, cfg.stream, 0) == LIBUSB_SUCCESS);
        initializeVolume();
        if (cfg.uac2()) configureClock();
        require(libusb_set_interface_alt_setting(handle, cfg.stream, cfg.alternate) == LIBUSB_SUCCESS);
        if (!cfg.uac2()) configureClock();
        require(readClock() == cfg.rate);
        require(writeMute(originalMute_));
    }

    bool setGain(float gain) {
        const auto target = wavtape::usb::boundedVolume(gain, minimum_, ceiling_, step_);
        if (!target) return false;
        if (gain == 0.f) {
            softwareMuted_ = true;
            return writeMute(true);
        }

        if (readMasterVolume() != *target) {
            if (!writeMute(true) || !writeMasterVolume(*target)) return false;
        }
        verifiedVolume_ = *target;
        softwareMuted_ = false;
        return writeMute(originalMute_);
    }

    bool acceptReadBackVolume(const uint8_t* data) {
        if (readVolume(data) == verifiedVolume_) return true;
        writeMute(true);
        return false;
    }

    bool acceptReadBackMute(const uint8_t* data) {
        if (data[0] == verifiedMute_) return true;
        writeMute(true);
        return false;
    }

    int hardwareState() const {
        if (verifiedVolume_ < -32768 || verifiedVolume_ > 32767 || verifiedMute_ < 0) return -1;
        return (verifiedMute_ << 16) | (verifiedVolume_ & 0xffff);
    }

    void silenceBeforeRelease() {
        if (volumeChanged) writeMute(true);
    }

    int clockSize() const { return cfg.uac2() ? 4 : 3; }
    uint8_t clockRecipient() const { return cfg.uac2() ? LIBUSB_RECIPIENT_INTERFACE : LIBUSB_RECIPIENT_ENDPOINT; }
    uint8_t clockReadRequest() const { return cfg.uac2() ? 1 : 0x81; }

    UsbConfig cfg;
    libusb_context* context = nullptr;
    libusb_device_handle* handle = nullptr;
    bool highSpeed = false;
    int periodMicros = 0;
    int feedbackBytes = 0;

private:
    void verifyDescriptors() {
        libusb_config_descriptor* raw = nullptr;
        require(libusb_get_active_config_descriptor(libusb_get_device(handle), &raw) == LIBUSB_SUCCESS);
        std::unique_ptr<libusb_config_descriptor, decltype(&libusb_free_config_descriptor)> config(raw, libusb_free_config_descriptor);
        bool control = false;
        bool output = false;
        bool feedback = false;
        int sync = 0;
        const int protocol = cfg.uac2() ? 0x20 : 0;
        for (unsigned i = 0; i < config->bNumInterfaces; ++i) {
            const auto& usbInterface = config->interface[i];
            for (int alt = 0; alt < usbInterface.num_altsetting; ++alt) {
                const auto& setting = usbInterface.altsetting[alt];
                if (setting.bInterfaceClass != 1 || setting.bInterfaceProtocol != protocol) continue;
                if (setting.bInterfaceNumber == cfg.control && setting.bInterfaceSubClass == 1 &&
                        setting.bAlternateSetting == 0) control = true;
                if (setting.bInterfaceNumber != cfg.stream || setting.bInterfaceSubClass != 2 ||
                        setting.bAlternateSetting != cfg.alternate) continue;
                for (unsigned j = 0; j < setting.bNumEndpoints; ++j) {
                    const auto& ep = setting.endpoint[j];
                    if ((ep.bmAttributes & 3) != LIBUSB_TRANSFER_TYPE_ISOCHRONOUS) continue;
                    if ((ep.wMaxPacketSize & 0xe000) || (!highSpeed && (ep.wMaxPacketSize & 0x1800))) continue;
                    const int multiplier = ((ep.wMaxPacketSize >> 11) & 3) + 1;
                    if (multiplier > 3) continue;
                    const int maxBytes = (ep.wMaxPacketSize & 0x7ff) * multiplier;
                    const int usage = (ep.bmAttributes >> 4) & 3;
                    if (ep.bEndpointAddress == cfg.output && ep.bInterval == cfg.interval && usage == 0) {
                        output = maxBytes == cfg.packetBytes;
                        sync = (ep.bmAttributes >> 2) & 3;
                    }
                    if (cfg.feedback && ep.bEndpointAddress == cfg.feedback &&
                            ep.bInterval == cfg.feedbackInterval && usage == 1) {
                        feedback = multiplier == 1 && maxBytes >= (highSpeed ? 4 : 3) && maxBytes <= 64;
                        feedbackBytes = maxBytes;
                    }
                }
            }
        }
        const auto requiredFrames = (static_cast<int64_t>(cfg.rate) * periodMicros + 999999) / 1000000;
        require(control && output && requiredFrames * cfg.frameBytes <= cfg.packetBytes &&
            (cfg.feedback != 0 ? feedback && sync == 1 : sync == 2 || sync == 3));
    }

    int control(bool input, uint8_t recipient, uint8_t request, uint16_t value, uint16_t index,
                uint8_t* data, uint16_t size) const {
        const auto type = static_cast<uint8_t>((input ? 0x80 : 0) | 0x20 | recipient);
        return libusb_control_transfer(handle, type, request, value, index, data, size, kControlTimeoutMs);
    }

    int readClock() const {
        uint8_t data[4]{};
        const int size = clockSize();
        if (control(true, clockRecipient(), clockReadRequest(), 0x100, cfg.clockIndex(), data, size) != size)
            return -1;
        const auto rate = readUnsigned(data, size);
        return rate <= 768000 ? static_cast<int>(rate) : -1;
    }

    bool setClock(int rate) const {
        const int size = clockSize();
        uint8_t data[4]{};
        for (int i = 0; i < size; ++i) data[i] = static_cast<uint8_t>(rate >> (8 * i));
        return control(false, clockRecipient(), 1, 0x100, cfg.clockIndex(), data, size) == size;
    }

    void configureClock() {
        initialClock_ = readClock();
        if (initialClock_ != cfg.rate) require(setClock(cfg.rate));
    }

    void restoreClock() {
        if (initialClock_ >= 8000 && initialClock_ != cfg.rate) setClock(initialClock_);
    }

    int getMaster(uint16_t selector, uint8_t request, uint8_t* data, uint16_t size) const {
        return control(true, LIBUSB_RECIPIENT_INTERFACE, request, selector, cfg.volumeIndex(), data, size);
    }

    int readMasterMute() const {
        uint8_t value = 0xff;
        return getMaster(0x100, cfg.uac2() ? 1 : 0x81, &value, 1) == 1 && value <= 1 ? value : -1;
    }

    int readMasterVolume(uint8_t uac1Command = 0x81) const {
        uint8_t bytes[2]{};
        return getMaster(0x200, cfg.uac2() ? 1 : uac1Command, bytes, 2) == 2 ? readVolume(bytes) : 65536;
    }

    bool writeMute(bool muted) {
        const int previous = readMasterMute();
        if (previous == muted) {
            verifiedMute_ = previous;
            return true;
        }
        uint8_t value = muted;
        const bool verified = previous >= 0 && control(false, LIBUSB_RECIPIENT_INTERFACE, 1, 0x100,
            cfg.volumeIndex(), &value, 1) == 1 && readMasterMute() == muted;
        verifiedMute_ = verified ? static_cast<int>(muted) : -1;
        return verified;
    }

    bool writeMasterVolume(int volume) {
        uint8_t bytes[2]{static_cast<uint8_t>(volume), static_cast<uint8_t>(static_cast<unsigned>(volume) >> 8)};
        safeVolumeKnown_ = control(false, LIBUSB_RECIPIENT_INTERFACE, 1, 0x200,
            cfg.volumeIndex(), bytes, 2) == 2 && readMasterVolume() == volume;
        verifiedVolume_ = safeVolumeKnown_ ? volume : 65536;
        return safeVolumeKnown_;
    }

    void readBackSafeVolume() {
        const int current = readMasterVolume();
        safeVolumeKnown_ = current >= minimum_ && current <= ceiling_;
        if (!safeVolumeKnown_) writeMute(true);
    }

    void initializeVolume() {
        const int mute = readMasterMute();
        require(mute >= 0);
        originalMute_ = mute != 0;
        const int prior = readMasterVolume();
        if (cfg.uac2()) {
            std::array<uint8_t, 50> response{};
            const int count = getMaster(0x200, 2, response.data(), response.size());
            require(count >= 8);
            const auto ranges = readUnsigned(response.data(), 2);
            require(ranges >= 1 && ranges <= 8 && count == 2 + static_cast<int>(ranges) * 6);
            bool found = false;
            for (unsigned i = 0; i < ranges; ++i) {
                const auto* range = response.data() + 2 + i * 6;
                const int minimum = readVolume(range);
                const int maximum = readVolume(range + 2);
                const int step = static_cast<int>(readUnsigned(range + 4, 2));
                const auto ceiling = wavtape::usb::safeCeiling(minimum, maximum, step, prior);
                if (!ceiling) continue;
                minimum_ = minimum;
                step_ = step;
                ceiling_ = *ceiling;
                found = true;
                break;
            }
            require(found);
        } else {
            minimum_ = readMasterVolume(0x82);
            const int maximum = readMasterVolume(0x83);
            step_ = readMasterVolume(0x84);
            require(step_ > 0 && step_ <= 32767);
            const auto ceiling = wavtape::usb::safeCeiling(minimum_, maximum, step_, prior);
            require(ceiling.has_value());
            ceiling_ = *ceiling;
        }

        volumeChanged = true;
        require(writeMute(true) && writeMasterVolume(ceiling_));
    }

    int fd_ = -1;
    int initialClock_ = -1;
    bool streamClaimed = false;
    bool controlClaimed = false;
    bool volumeChanged = false;
    bool originalMute_ = false;
    bool softwareMuted_ = false;
    bool safeVolumeKnown_ = false;
    int minimum_ = 0;
    int ceiling_ = 0;
    int step_ = 1;
    int verifiedVolume_ = 65536;
    int verifiedMute_ = -1;
};

struct Transfer {
    explicit Transfer(int packets, size_t bytes) : storage(bytes), usb(libusb_alloc_transfer(packets)) {
        require(usb != nullptr);
    }
    Transfer(const Transfer&) = delete;
    Transfer& operator=(const Transfer&) = delete;
    ~Transfer() { libusb_free_transfer(usb); }

    static void LIBUSB_CALL complete(libusb_transfer* transfer) {
        auto& slot = *static_cast<Transfer*>(transfer->user_data);
        slot.active = false;
        slot.completePending = true;
    }

    void submit() {
        require(libusb_submit_transfer(usb) == LIBUSB_SUCCESS);
        active = true;
    }

    void iso(libusb_device_handle* handle, int endpoint, int count, int bytes) {
        libusb_fill_iso_transfer(usb, handle, static_cast<uint8_t>(endpoint), storage.data(), bytes,
            count, complete, this, kTransferTimeoutMs);
    }

    void cancel() {
        if (active) libusb_cancel_transfer(usb);
    }

    std::vector<uint8_t> storage;
    libusb_transfer* usb;
    bool active = false;
    bool completePending = false;
    uint64_t sequence = 0;
    std::array<unsigned, kMaxPackets> musicBytes{};
};

class Engine {
public:
    Engine(int fd, UsbConfig config)
        : device_(std::make_unique<Device>(config)),
          config_(config),
          queue_(static_cast<size_t>(config.rate / 10) * config.frameBytes) {
        device_->open(fd);
        hardwareState_ = device_->hardwareState();
        packetCount_ = std::clamp(4000 / device_->periodMicros, 1, kMaxPackets);
        for (auto& slot : audio_) slot = std::make_unique<Transfer>(packetCount_, config.packetBytes * packetCount_);
        if (config.feedback) feedback_ = std::make_unique<Transfer>(1, device_->feedbackBytes);
        controlProbe_ = std::make_unique<Transfer>(0, LIBUSB_CONTROL_SETUP_SIZE + device_->clockSize());
    }

    static void launch(const std::shared_ptr<Engine>& engine) {
        std::thread([engine] { engine->run(); }).detach();
    }

    int write(const uint8_t* source, int count) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!healthy_ || stopping_ || count < 0 || count % config_.frameBytes) return -1;
        const int result = static_cast<int>(queue_.write(source, static_cast<size_t>(count)));
        cv_.notify_all();
        return result;
    }

    bool setPlaying(bool playing) {
        std::unique_lock<std::mutex> lock(mutex_);
        if (!healthy_ || stopping_) return false;
        playing_ = playing;
        if (playing) quiescent_ = false;
        else intact_ = false;
        cv_.notify_all();
        if (!playing && !cv_.wait_for(lock, milliseconds(kTransferTimeoutMs + 50),
                [this] { return quiescent_ || !healthy_ || stopping_; })) {
            healthy_ = false;
            cv_.notify_all();
        }
        return healthy_ && !stopping_;
    }

    bool command(bool flush, float gain = 0.f) {
        std::lock_guard<std::mutex> owner(commandMutex_);
        std::unique_lock<std::mutex> lock(mutex_);
        if (!healthy_ || stopping_) return false;
        commandKind_ = flush ? Command::Flush : Command::Volume;
        gain_ = gain;
        commandDone_ = false;
        cv_.notify_all();
        if (!cv_.wait_for(lock, seconds(2), [this] { return commandDone_ || !healthy_ || stopping_; })) {
            healthy_ = intact_ = false;
            cv_.notify_all();
            return false;
        }
        return commandDone_ && healthy_ && !stopping_;
    }

    int64_t playedFrames() {
        std::lock_guard<std::mutex> lock(mutex_);
        return frames_;
    }

    int hardwareState() {
        std::lock_guard<std::mutex> lock(mutex_);
        return healthy_ && !stopping_ ? hardwareState_ : -1;
    }

    bool healthy(bool requireIntegrity) {
        std::lock_guard<std::mutex> lock(mutex_);
        return healthy_ && !stopping_ && (!requireIntegrity || intact_);
    }

    bool closeAndWait() {
        std::unique_lock<std::mutex> lock(mutex_);
        stopping_ = true;
        intact_ = false;
        cv_.notify_all();
        return cv_.wait_for(lock, milliseconds(1500), [this] { return released_; });
    }

private:
    enum class Command { None, Flush, Volume };

    void run() noexcept {
        try { stream(); } catch (...) { fail(); }
        device_->silenceBeforeRelease();
        drain();
        // These objects own transfer memory or the configured USB interface.
        // They can only be destroyed after every callback has been delivered.
        for (auto& slot : audio_) slot.reset();
        feedback_.reset();
        controlProbe_.reset();
        device_.reset();
        {
            std::lock_guard<std::mutex> lock(mutex_);
            healthy_ = intact_ = false;
            released_ = true;
            cv_.notify_all();
        }
    }

    void fail() {
        std::lock_guard<std::mutex> lock(mutex_);
        healthy_ = intact_ = false;
        cv_.notify_all();
    }

    void stream() {
        PacketCadence cadence(config_.rate, device_->periodMicros);
        bool running = false;
        bool feedbackReady = !feedback_;
        auto lastFeedback = steady_clock::now();
        auto nextProbe = lastFeedback + milliseconds(750);
        for (;;) {
            std::unique_lock<std::mutex> lock(mutex_);
            if (!healthy_ || stopping_) return;
            reapAudio();
            if (!healthy_) return;
            if (controlProbe_->completePending) {
                controlProbe_->completePending = false;
                require(controlProbe_->usb->status == LIBUSB_TRANSFER_COMPLETED &&
                    controlProbe_->usb->actual_length == (probe_ == 1 ? 2 : probe_ == 2 ? 1 : device_->clockSize()));
                const auto* data = libusb_control_transfer_get_data(controlProbe_->usb);
                if (probe_ == 1) require(device_->acceptReadBackVolume(data));
                else if (probe_ == 2) require(device_->acceptReadBackMute(data));
                else require(readUnsigned(data, device_->clockSize()) == static_cast<unsigned>(config_.rate));
            }
            if (commandKind_ != Command::None && !controlProbe_->active) {
                const auto kind = commandKind_;
                const float gain = gain_;
                commandKind_ = Command::None;
                lock.unlock();
                if (kind == Command::Flush) drain();
                else require(device_->setGain(gain));
                lock.lock();
                if (kind == Command::Flush) {
                    queue_.clear();
                    frames_ = 0;
                    intact_ = running = false;
                    cadence = PacketCadence(config_.rate, device_->periodMicros);
                    feedbackReady = !feedback_;
                }
                hardwareState_ = device_->hardwareState();
                commandDone_ = true;
                cv_.notify_all();
                continue;
            }

            const auto now = steady_clock::now();
            if (playing_) {
                if (!running) {
                    lastFeedback = now;
                    feedbackReady = !feedback_;
                    running = true;
                }
                if (feedback_) {
                    auto& response = *feedback_;
                    if (response.completePending) {
                        response.completePending = false;
                        require(response.usb->status == LIBUSB_TRANSFER_COMPLETED);
                        const auto& packet = response.usb->iso_packet_desc[0];
                        if (packet.status == LIBUSB_TRANSFER_COMPLETED &&
                            packet.actual_length <= response.storage.size() &&
                            cadence.acceptFeedback(response.storage.data(), packet.actual_length, device_->highSpeed)) {
                            feedbackReady = true;
                            lastFeedback = now;
                        }
                    }
                    require(now - lastFeedback < seconds(2));
                    if (!response.active) {
                        response.iso(device_->handle, config_.feedback, 1, device_->feedbackBytes);
                        response.usb->iso_packet_desc[0].length = device_->feedbackBytes;
                        response.submit();
                    }
                }
                if (!controlProbe_->active && now >= nextProbe) {
                    probe_ = (probe_ + 1) % 3;
                    submitControlProbe();
                    nextProbe = now + milliseconds(500);
                }
                for (auto& slot : audio_) {
                    if (!slot->active && !slot->completePending) fillAudio(*slot, cadence, feedbackReady);
                }
            } else {
                running = false;
                if (feedback_) feedback_->completePending = false;
                const bool audioPending = std::any_of(audio_.begin(), audio_.end(), [](const auto& slot) {
                    return slot->active || slot->completePending;
                });
                if (!audioPending && !quiescent_) {
                    quiescent_ = true;
                    cv_.notify_all();
                }
            }

            if (!hasTransfers()) {
                cv_.wait(lock, [this] { return stopping_ || !healthy_ || playing_ || commandKind_ != Command::None; });
                continue;
            }
            lock.unlock();
            timeval timeout{0, 4000};
            const int result = libusb_handle_events_timeout(device_->context, &timeout);
            require(result == LIBUSB_SUCCESS || result == LIBUSB_ERROR_INTERRUPTED);
        }
    }

    void fillAudio(Transfer& slot, PacketCadence& cadence, bool clockReady) {
        std::array<unsigned, kMaxPackets> lengths{};
        int position = 0;
        for (int i = 0; i < packetCount_; ++i) {
            const int length = cadence.nextFrames() * config_.frameBytes;
            require(length >= 0 && length <= config_.packetBytes);
            lengths[i] = static_cast<unsigned>(length);
            auto* destination = slot.storage.data() + position;
            const auto fromQueue = clockReady ? queue_.read(destination, static_cast<size_t>(length)) : 0;
            slot.musicBytes[i] = static_cast<unsigned>(fromQueue);
            if (fromQueue != static_cast<size_t>(length)) {
                std::memset(destination + fromQueue, 0, length - fromQueue);
                intact_ = false;
            }
            position += length;
        }
        slot.iso(device_->handle, config_.output, packetCount_, position);
        slot.sequence = nextSequence_++;
        for (int i = 0; i < packetCount_; ++i) slot.usb->iso_packet_desc[i].length = lengths[i];
        slot.submit();
    }

    void reapAudio() {
        // Advance only the contiguous completed packet sequence. If a packet
        // cannot be verified, stop before accepting a new media buffer.
        for (;;) {
            Transfer* next = nullptr;
            for (auto& slot : audio_) {
                if (slot->completePending && slot->sequence == nextCompletion_) next = slot.get();
            }
            if (!next) return;
            next->completePending = false;
            ++nextCompletion_;
            if (next->usb->status != LIBUSB_TRANSFER_COMPLETED) {
                healthy_ = intact_ = false;
                return;
            }
            bool clean = true;
            int sourceFrames = 0;
            for (int i = 0; i < packetCount_; ++i) {
                const auto& packet = next->usb->iso_packet_desc[i];
                const auto status = wavtape::usb::validateCompletion(packet.status == LIBUSB_TRANSFER_COMPLETED,
                    packet.length, packet.actual_length, next->musicBytes[i], config_.frameBytes);
                sourceFrames += static_cast<int>(status.confirmedFrames);
                if (!status.exact) {
                    frames_ += sourceFrames;
                    healthy_ = intact_ = false;
                    return;
                }
                clean = clean && next->musicBytes[i] == packet.length;
            }
            frames_ += sourceFrames;
            intact_ = clean && sourceFrames > 0 && playing_;
        }
    }

    void submitControlProbe() {
        const auto type = static_cast<uint8_t>(0xa0 | (probe_ == 0 ?
            device_->clockRecipient() : static_cast<uint8_t>(LIBUSB_RECIPIENT_INTERFACE)));
        const auto request = probe_ == 0 ? device_->clockReadRequest() : (config_.uac2() ? 1 : 0x81);
        const int selector = probe_ == 1 ? 0x200 : 0x100;
        const int index = probe_ == 0 ? config_.clockIndex() : config_.volumeIndex();
        libusb_fill_control_setup(controlProbe_->storage.data(), type, request, selector, index,
            probe_ == 1 ? 2 : probe_ == 2 ? 1 : device_->clockSize());
        libusb_fill_control_transfer(controlProbe_->usb, device_->handle, controlProbe_->storage.data(), Transfer::complete,
            controlProbe_.get(), kControlTimeoutMs);
        controlProbe_->submit();
    }

    bool hasTransfers() const {
        for (const auto& slot : audio_) if (slot->active) return true;
        return (feedback_ && feedback_->active) || controlProbe_->active;
    }

    void drain() {
        for (auto& slot : audio_) slot->cancel();
        if (feedback_) feedback_->cancel();
        controlProbe_->cancel();
        while (hasTransfers()) {
            timeval timeout{0, 10000};
            const int result = libusb_handle_events_timeout(device_->context, &timeout);
            if (result != LIBUSB_SUCCESS && result != LIBUSB_ERROR_INTERRUPTED) {
                // Keep ownership and continue reaping a removed/broken device.
                // Returning early would free transfers still owned by usbfs.
                std::this_thread::sleep_for(milliseconds(20));
            }
        }
        for (auto& slot : audio_) slot->completePending = false;
        if (feedback_) feedback_->completePending = false;
        controlProbe_->completePending = false;
        nextCompletion_ = nextSequence_;
    }

    std::unique_ptr<Device> device_;
    const UsbConfig config_;
    std::mutex mutex_;
    std::mutex commandMutex_;
    std::condition_variable cv_;
    PcmRing queue_;
    std::array<std::unique_ptr<Transfer>, kAudioSlots> audio_;
    std::unique_ptr<Transfer> feedback_;
    std::unique_ptr<Transfer> controlProbe_;
    int probe_ = 2;
    int hardwareState_ = -1;
    int packetCount_ = 0;
    int64_t frames_ = 0;
    uint64_t nextSequence_ = 0;
    uint64_t nextCompletion_ = 0;
    bool playing_ = false;
    bool quiescent_ = true;
    bool stopping_ = false;
    bool healthy_ = true;
    bool intact_ = false;
    bool released_ = false;
    Command commandKind_ = Command::None;
    float gain_ = 0.f;
    bool commandDone_ = false;
};

std::mutex lifecycle;
std::mutex registry;
std::shared_ptr<Engine> active;
std::weak_ptr<Engine> closing;
jlong activeId = 0;
jlong lastId = 0;

std::shared_ptr<Engine> session(jlong id) {
    std::lock_guard<std::mutex> lock(registry);
    return id > 0 && id == activeId ? active : nullptr;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeOpen(
    JNIEnv*, jobject, jint fd, jint stream, jint alternate, jint endpoint, jint feedback, jint version,
    jint clock, jint control, jint rate, jint frameBytes, jint packetBytes, jint interval,
    jint feedbackInterval, jint feature) {
    const UsbConfig config{stream, alternate, endpoint, feedback, version, clock, control, rate,
        frameBytes, packetBytes, interval, feedbackInterval, feature};
    if (fd < 0 || !config.valid()) return 0;
    std::lock_guard<std::mutex> transition(lifecycle);
    {
        std::lock_guard<std::mutex> lock(registry);
        if (active || !closing.expired() || lastId == std::numeric_limits<jlong>::max()) return 0;
    }
    try {
        auto engine = std::make_shared<Engine>(fd, config);
        Engine::launch(engine);
        std::lock_guard<std::mutex> lock(registry);
        active = std::move(engine);
        activeId = ++lastId;
        return activeId;
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeWrite(
    JNIEnv* env, jobject, jlong id, jobject buffer, jint offset, jint count) {
    if (!buffer || offset < 0 || count < 0) return -1;
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    const auto engine = session(id);
    if (!engine || !data || offset > capacity || count > capacity - offset) return -1;
    return engine->write(data + offset, count);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativePlayedFrames(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine ? engine->playedFrames() : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeHealthy(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine && engine->healthy(false);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeIntegrity(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine && engine->healthy(true);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeHardwareState(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine ? engine->hardwareState() : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeStart(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine && engine->setPlaying(true);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativePause(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine && engine->setPlaying(false);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeFlush(JNIEnv*, jobject, jlong id) {
    const auto engine = session(id);
    return engine && engine->command(true);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeSetVolume(JNIEnv*, jobject, jlong id, jfloat gain) {
    const auto engine = session(id);
    return engine && engine->command(false, gain);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_playback_nativeaudio_UsbPcmTransport_nativeClose(JNIEnv*, jobject, jlong id) {
    std::lock_guard<std::mutex> transition(lifecycle);
    std::shared_ptr<Engine> engine;
    {
        std::lock_guard<std::mutex> lock(registry);
        if (id <= 0 || id != activeId || !active) return;
        engine = std::move(active);
        activeId = 0;
        closing = engine;
    }
    if (engine->closeAndWait()) {
        // No fresh open until the old worker has released all resources.
        closing.reset();
    }
}
