package com.example.echo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EchoSpeechModelTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun supportedSpeechModelsAreVersionPinnedAndUnsupportedLocalesRemainLocal() {
        assertEquals("vosk-model-small-hi-0.22", echoSpeechModel("hi-IN")?.id)
        assertEquals(37_573_330L, echoSpeechModel("en-IN")?.bytes)
        assertEquals(64, echoSpeechModel("en")?.sha256?.length)
        assertNull(echoSpeechModel("pa-Guru-IN"))
    }

    @Test fun extractionRequiresTheVersionedRootAndCompleteModel() = runBlocking {
        val model = requireNotNull(echoSpeechModel("en"))
        val files = listOf("am/final.mdl", "conf/model.conf", "graph/HCLr.fst")
        val destination = File(temporary.root, "valid")
        val archive = zip("valid.zip", files.map { "${model.id}/$it" })
        unpackEchoModel(archive, destination, model.id)
        assertTrue(files.all { File(destination, it).isFile })
        val partial = zip("incomplete.zip", listOf("${model.id}/am/final.mdl"))
        assertTrue(runCatching { unpackEchoModel(partial, File(temporary.root, "partial"), model.id) }
            .exceptionOrNull() is IOException)
    }

    @Test fun zipPathsCannotEscapePrivateModelStaging() = runBlocking {
        val path = File(temporary.root, "unexpected")
        val payload = zip("escape.zip", listOf("model/../../unexpected"))
        assertTrue(runCatching { unpackEchoModel(payload, File(temporary.root, "stage"), "model") }
            .exceptionOrNull() is IOException)
        assertFalse(path.exists())
    }

    private fun zip(name: String, paths: List<String>): File = temporary.newFile(name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for (path in paths) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }
    }
}
