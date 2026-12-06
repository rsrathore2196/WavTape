package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import android.content.res.Configuration
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.platform.LocalConfiguration
import com.example.ui.util.landscapeSafeHorizontalPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.UserProfile
import com.example.data.model.CountryData
import com.example.data.model.CountryItem
import com.example.data.model.LanguageData
import com.example.ui.screens.CountryPickerBottomSheet
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.LocalAppColors
import com.example.ui.screens.settings.SettingsOptionIcon
import com.example.ui.screens.settings.profileBadgeGradient
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradientMask

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditProfileSheet(
    userProfile: UserProfile,
    onDismiss: () -> Unit,
    onSave: (UserProfile) -> Unit
) {
    val appColors = LocalAppColors.current
    val isDark = appColors.isDark
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != androidx.compose.material3.SheetValue.Hidden })
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val hideKeyboard = { keyboard?.hide(); Unit }
    val focusManager = LocalFocusManager.current

    var nameInput by remember { mutableStateOf(userProfile.name) }
    var selectedLanguages by remember { mutableStateOf(userProfile.languages.toSet()) }
    var selectedCountry by remember {
        mutableStateOf(
            CountryData.findCountry(userProfile.countryCode)
                ?: CountryData.findCountry(userProfile.country)
                ?: CountryData.allCountries.first()
        )
    }
    var isCountryPickerOpen by remember { mutableStateOf(false) }
    var avatarId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(userProfile.avatarId) }
    var avatarUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(userProfile.avatarUri) }
    var cropSourceUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var avatarPickerOpen by remember { mutableStateOf(false) }
    var avatarError by remember { mutableStateOf<String?>(null) }
    var avatarPreparing by remember { mutableStateOf(false) }
    var avatarRequest by remember { mutableStateOf(0L) }
    val avatarContext = androidx.compose.ui.platform.LocalContext.current
    val avatarDrafts = remember(avatarContext) {
        com.example.data.local.AvatarDraftSession(avatarContext, avatarUri.takeIf { it != userProfile.avatarUri })
    }
    androidx.compose.runtime.DisposableEffect(avatarDrafts) {
        onDispose {
            val rotating = generateSequence(avatarContext) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>().firstOrNull()?.isChangingConfigurations == true
            avatarDrafts.close(preserve = avatarUri.takeIf { rotating })
        }
    }
    val chooseImage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            avatarRequest++
            cropSourceUri = uri.toString()
            avatarError = null
        }
    }

    val bg = appColors.scaffoldBackground
    val cardBg = appColors.cardBackground
    val cardBorder = appColors.cardBorder
    val textPrimary = appColors.textPrimary
    val textMuted = appColors.textMuted
    val primaryAccent = appColors.primaryAccent
    val badgeFill = remember(appColors) { appColors.accentBrush(alpha = .12f) }
    val badgeGradient = remember(appColors) { appColors.profileBadgeGradient(cardBg, .12f) }
    val selectionOpacity = if (isDark) .22f else .16f
    val selectionFill = remember(appColors, selectionOpacity) { appColors.accentBrush(alpha = selectionOpacity) }
    val selectionBorder = remember(appColors) { appColors.accentBrush(alpha = .75f) }
    val selectionGradient = remember(appColors, selectionOpacity) {
        appColors.profileBadgeGradient(cardBg, selectionOpacity)
    }

    val isFormValid = nameInput.trim().isNotBlank() && selectedLanguages.isNotEmpty()

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    ModalBottomSheet(
        onDismissRequest = hideKeyboard,
        properties = androidx.compose.material3.ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        sheetState = sheetState,
        sheetMaxWidth = if (landscape) 760.dp else BottomSheetDefaults.SheetMaxWidth,
        containerColor = bg,
        tonalElevation = 0.dp,
        dragHandle = null
    ) {
        com.example.ui.util.ConfigureLandscapeDialogWindow(clearDim = false, clearElevation = true, edgeToEdge = false)
        androidx.activity.compose.BackHandler(enabled = !isCountryPickerOpen && !avatarPickerOpen && cropSourceUri == null) { keyboard?.hide() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .statusBarsPadding()
                .then(if (landscape) Modifier.navigationBarsPadding().landscapeSafeHorizontalPadding(true) else Modifier)
                .padding(horizontal = 20.dp, vertical = if (landscape) 10.dp else 16.dp)
                .imePadding()
                .testTag("edit_profile_sheet")
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .testTag("edit_profile_fields")
            ) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text(
                            text = "Edit Profile & Preferences",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        Text(
                            text = "Customize your recommendations & identity",
                            fontSize = 12.sp,
                            color = textMuted
                        )
                    }
                    IconButton(onClick = {
                        hideKeyboard()
                        focusManager.clearFocus(force = true)
                        onDismiss()
                    }, modifier = Modifier.testTag("edit_profile_close")) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = "Close profile editor",
                            tint = textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(if (landscape) 10.dp else 16.dp))

                @Composable
                fun AvatarSection() {
                    Box(Modifier.size(if (landscape) 84.dp else 96.dp)) {
                        ProfileAvatar(userProfile.copy(avatarId = avatarId, avatarUri = avatarUri),
                            Modifier.size(if (landscape) 76.dp else 88.dp).align(Alignment.Center).testTag("edit_profile_avatar_image"))
                        IconButton(onClick = { hideKeyboard(); avatarPickerOpen = true },
                            modifier = Modifier.align(Alignment.BottomEnd).size(36.dp).clip(CircleShape)
                                .background(appColors.heroGradient).border(BorderStroke(2.dp, bg), CircleShape)
                                .testTag("edit_profile_avatar")) {
                            Icon(androidx.compose.material.icons.Icons.Default.Edit, "Edit avatar",
                                tint = appColors.onAccentGradient, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (avatarError != null) Text(avatarError.orEmpty(), color = textMuted, fontSize = 12.sp)
                }

                @Composable
                fun DisplayNameCard() {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = cardBg),
                        border = BorderStroke(1.dp, cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SettingsOptionIcon(Icons.Default.Person, size = 28.dp, glyphSize = 16.dp, useAccentGradient = true)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Display Name",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            OutlinedTextField(
                                value = nameInput,
                                onValueChange = { if (it.length <= 40) nameInput = it },
                                placeholder = { Text("Your name", color = textMuted, fontSize = 14.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Words,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                                shape = RoundedCornerShape(10.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = primaryAccent,
                                    unfocusedBorderColor = cardBorder,
                                    focusedTextColor = textPrimary,
                                    unfocusedTextColor = textPrimary,
                                    focusedContainerColor = appColors.inputBackground,
                                    unfocusedContainerColor = appColors.inputBackground
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edit_profile_name_input")
                            )
                        }
                    }
                }

                @Composable
                fun LanguagesCard() {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = cardBg),
                        border = BorderStroke(1.dp, cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SettingsOptionIcon(Icons.Default.Language, size = 28.dp, glyphSize = 16.dp, useAccentGradient = true)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Preferred Languages",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.Transparent,
                                    modifier = Modifier.background(badgeFill, RoundedCornerShape(6.dp))
                                ) {
                                    Text(
                                        text = "${selectedLanguages.size} active",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = LocalTextStyle.current.copy(brush = badgeGradient.brush()),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                LanguageData.allLanguages.forEach { lang ->
                                    val isSelected = selectedLanguages.contains(lang.name)
                                    val chipShape = RoundedCornerShape(10.dp)
                                    Surface(
                                        shape = chipShape,
                                        color = if (isSelected) Color.Transparent else appColors.chipBackground,
                                        border = if (isSelected) BorderStroke(1.dp, selectionBorder) else BorderStroke(1.dp, cardBorder),
                                        modifier = Modifier
                                            .clip(chipShape)
                                            .then(if (isSelected) Modifier.background(selectionFill) else Modifier)
                                            .clickable {
                                                selectedLanguages = if (isSelected) {
                                                    if (selectedLanguages.size > 1) selectedLanguages - lang.name else selectedLanguages
                                                } else {
                                                    selectedLanguages + lang.name
                                                }
                                            }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(12.dp).brandGradientMask(selectionGradient)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                            }
                                            Text(
                                                text = lang.name,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) textPrimary else textMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                @Composable
                fun CountryCard() {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = cardBg),
                        border = BorderStroke(1.dp, cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SettingsOptionIcon(Icons.Default.Public, size = 28.dp, glyphSize = 16.dp, useAccentGradient = true)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Country (Regional Charts)",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            val countryBoxBg = if (appColors.isAmoled) {
                                Color(0xFF0A0A0A)
                            } else {
                                appColors.inputBackground
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = countryBoxBg,
                                border = BorderStroke(1.dp, cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { isCountryPickerOpen = true }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(text = selectedCountry.flag, fontSize = 20.sp)
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            Text(
                                                text = selectedCountry.name,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            )
                                            Text(
                                                text = "Code: ${selectedCountry.code}",
                                                fontSize = 11.sp,
                                                color = textMuted
                                            )
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val changeGradient = remember(appColors, countryBoxBg) {
                                            appColors.profileBadgeGradient(countryBoxBg, .12f)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color.Transparent,
                                            modifier = Modifier.background(badgeFill, RoundedCornerShape(6.dp))
                                        ) {
                                            Text(
                                                text = "CHANGE",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                style = LocalTextStyle.current.copy(brush = changeGradient.brush()),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.Default.ArrowDropDown,
                                            contentDescription = null,
                                            tint = textMuted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (landscape) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(0.45f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AvatarSection()
                            DisplayNameCard()
                            CountryCard()
                        }
                        Column(
                            modifier = Modifier.weight(0.55f),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LanguagesCard()
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                } else {
                    Box(Modifier.align(Alignment.CenterHorizontally)) { AvatarSection() }
                    Spacer(Modifier.height(16.dp))
                    DisplayNameCard()
                    Spacer(modifier = Modifier.height(14.dp))
                    LanguagesCard()
                    Spacer(modifier = Modifier.height(14.dp))
                    CountryCard()
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }

            // Save Button
            com.example.ui.theme.AccentButton(
                onClick = {
                    if (isFormValid) {
                        onSave(
                            userProfile.copy(
                                name = nameInput.trim(),
                                languages = selectedLanguages.toList(),
                                country = selectedCountry.name,
                                countryCode = selectedCountry.code,
                                flag = selectedCountry.flag,
                                isOnboardingCompleted = true,
                                avatarId = avatarId, avatarUri = avatarUri
                            )
                        )
                        avatarDrafts.keep(avatarUri)
                        onDismiss()
                    }
                },
                enabled = isFormValid && !avatarPreparing && cropSourceUri == null,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryAccent,
                    contentColor = appColors.onPrimaryAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_profile_button")
            ) {
                Text(
                    text = "Save Profile Changes",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(if (landscape) 6.dp else 16.dp))
        }
    }

    if (avatarPickerOpen) AvatarPickerDialog(avatarId, avatarUri.isNotBlank(),
        onSelect = {
            avatarRequest++
            avatarId = it; avatarUri = ""; avatarDrafts.discardExcept("")
            avatarPreparing = false; avatarPickerOpen = false; avatarError = null
        },
        onChooseImage = { avatarPickerOpen = false; chooseImage.launch(arrayOf("image/*")) },
        onDismiss = { avatarPickerOpen = false })

    cropSourceUri?.let { source ->
        androidx.compose.runtime.key(source) {
            AvatarCropPage(android.net.Uri.parse(source), onDismiss = {
                avatarRequest++
                cropSourceUri = null
                avatarPreparing = false
            }, onSubmit = { bitmap, transform ->
                val request = ++avatarRequest
                avatarPreparing = true
                try {
                    val cropped = avatarDrafts.selectCropped(bitmap, transform)
                    if (request == avatarRequest && cropSourceUri == source) {
                        avatarUri = cropped
                        avatarDrafts.discardExcept(cropped)
                        avatarError = null
                        cropSourceUri = null
                    } else {
                        avatarDrafts.discardExcept(avatarUri)
                    }
                } finally { if (request == avatarRequest) avatarPreparing = false }
            })
        }
    }

    if (isCountryPickerOpen) {
        CountryPickerBottomSheet(
            currentCountry = selectedCountry,
            onSelect = {
                selectedCountry = it
                isCountryPickerOpen = false
            },
            onDismiss = { isCountryPickerOpen = false }
        )
    }
}
