package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.character.CharacterMediaSlot
import com.example.character.CharacterRating
import com.example.character.ExampleDialogueTurn
import com.example.character.LorebookEntry
import com.example.character.RoleplayCharacterDraft
import com.example.character.RoleplayPromptEngine
import com.example.ui.CharacterStudioUiState
import java.io.File

@Composable
fun CharacterStudioContent(
    studioState: CharacterStudioUiState,
    onCloseStudio: () -> Unit,
    onSetStep: (Int) -> Unit,
    onUpdateDraft: ((RoleplayCharacterDraft) -> RoleplayCharacterDraft) -> Unit,
    onClearDraft: () -> Unit,
    onSave: () -> Unit,
    onOpenGenerateModal: () -> Unit,
    onPickMedia: (Uri, CharacterMediaSlot) -> Unit,
    onPickGalleryMedia: (List<Uri>) -> Unit,
    onRemoveGalleryImage: (String) -> Unit,
    onImportLorebook: (Uri) -> Unit
) {
    val draft = studioState.draft
    val isEditingExisting = draft.id > 0L

    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) onPickMedia(uri, CharacterMediaSlot.AVATAR) }

    val backgroundPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) onPickMedia(uri, CharacterMediaSlot.BACKGROUND) }

    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(RoleplayCharacterDraft.MAX_GALLERY_IMAGES)
    ) { uris -> if (uris.isNotEmpty()) onPickGalleryMedia(uris) }

    val lorebookPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportLorebook(uri) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("character_studio_screen")
    ) {
        // Studio Header Bar
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onCloseStudio,
                            modifier = Modifier.testTag("studio_back_btn")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Characters")
                        }
                        Text(
                            text = if (isEditingExisting) "Edit Character" else "Create Character",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenGenerateModal,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("studio_generate_btn")
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Generate", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = onClearDraft,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.testTag("studio_clear_btn")
                        ) {
                            Text("Clear", style = MaterialTheme.typography.labelMedium)
                        }
                        Button(
                            onClick = onSave,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("save_character_btn")
                        ) {
                            Text("Save", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // 3-Step Pills
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("1. Display", "2. Build", "3. LLM").forEachIndexed { idx, label ->
                        val active = studioState.currentStep == idx
                        Surface(
                            onClick = { onSetStep(idx) },
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("studio_step_tab_$idx")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            }
        }

        AnimatedContent(
            targetState = studioState.currentStep,
            transitionSpec = {
                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
            },
            label = "character_studio_step_transition",
            modifier = Modifier.weight(1f)
        ) { step ->
            when (step) {
                0 -> DisplayInfoStep(
                    draft = draft,
                    onUpdateDraft = onUpdateDraft,
                    onPickAvatar = {
                        avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                    onClearAvatar = { onUpdateDraft { it.copy(avatarPath = null) } },
                    onPickBackground = {
                        backgroundPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onClearBackground = { onUpdateDraft { it.copy(backgroundPath = null) } },
                    onPickGallery = {
                        galleryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onRemoveGalleryImage = onRemoveGalleryImage,
                    onNextStep = { onSetStep(1) }
                )
                1 -> BuildCharacterStep(
                    draft = draft,
                    onUpdateDraft = onUpdateDraft,
                    onImportLorebook = {
                        lorebookPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    onPrevStep = { onSetStep(0) },
                    onNextStep = { onSetStep(2) }
                )
                else -> LlmSettingsStep(
                    draft = draft,
                    onUpdateDraft = onUpdateDraft,
                    onPrevStep = { onSetStep(1) },
                    onSave = onSave
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayInfoStep(
    draft: RoleplayCharacterDraft,
    onUpdateDraft: ((RoleplayCharacterDraft) -> RoleplayCharacterDraft) -> Unit,
    onPickAvatar: () -> Unit,
    onClearAvatar: () -> Unit,
    onPickBackground: () -> Unit,
    onClearBackground: () -> Unit,
    onPickGallery: () -> Unit,
    onRemoveGalleryImage: (String) -> Unit,
    onNextStep: () -> Unit
) {
    var tagInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Step 1: Add Display Info",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "This display information will not influence the character's LLM prompt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Avatar*
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Avatar*", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Upload a PNG, JPG, GIF, or WEBP image, or a short silent MP4 clip. Width and height must be between 512 and 4200 pixels. Images must be under 15 MB; MP4s are muted and must be under 10 MB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MediaPreviewBox(
                            path = draft.avatarPath,
                            placeholderLabel = "Avatar",
                            modifier = Modifier
                                .size(76.dp)
                                .clickable { onPickAvatar() }
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onPickAvatar,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.testTag("pick_avatar_btn")
                            ) {
                                Text(if (draft.avatarPath == null) "Choose Avatar" else "Change Avatar")
                            }
                            if (draft.avatarPath != null) {
                                TextButton(onClick = onClearAvatar, contentPadding = PaddingValues(0.dp)) {
                                    Text("Remove", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Background Image
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Background Image", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Optionally upload a PNG, JPG, GIF, or WEBP image up to 2500x2500 pixels and under 15 MB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MediaPreviewBox(
                            path = draft.backgroundPath,
                            placeholderLabel = "BG",
                            modifier = Modifier
                                .size(width = 96.dp, height = 64.dp)
                                .clickable { onPickBackground() }
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onPickBackground,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.testTag("pick_background_btn")
                            ) {
                                Text(if (draft.backgroundPath == null) "Choose File" else "Change Background")
                            }
                            if (draft.backgroundPath != null) {
                                TextButton(onClick = onClearBackground, contentPadding = PaddingValues(0.dp)) {
                                    Text("Remove", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Gallery (up to 10 images)
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Gallery", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${draft.galleryPaths.size}/${RoleplayCharacterDraft.MAX_GALLERY_IMAGES}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        "Optionally upload up to 10 images. Each must be a PNG, JPG, GIF, or WEBP image up to 4200x4200 pixels and under 15 MB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onPickGallery,
                            enabled = draft.galleryPaths.size < RoleplayCharacterDraft.MAX_GALLERY_IMAGES,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.testTag("pick_gallery_btn")
                        ) {
                            Text("Choose Files")
                        }
                        Text(
                            text = if (draft.galleryPaths.isEmpty()) "No file chosen" else "${draft.galleryPaths.size} image(s) added",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (draft.galleryPaths.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(draft.galleryPaths, key = { it }) { path ->
                                Box(modifier = Modifier.size(74.dp)) {
                                    AsyncImage(
                                        model = File(path),
                                        contentDescription = "Gallery image",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(10.dp))
                                    )
                                    Surface(
                                        onClick = { onRemoveGalleryImage(path) },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(22.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Remove image",
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Display Name (0/100)
        item {
            CharacterCountTextField(
                value = draft.displayName,
                onValueChange = { v -> onUpdateDraft { it.copy(displayName = v.take(RoleplayCharacterDraft.MAX_NAME_CHARS)) } },
                label = "Display Name",
                helper = "The character's display name.",
                maxChars = RoleplayCharacterDraft.MAX_NAME_CHARS,
                singleLine = true,
                testTag = "char_display_name_input"
            )
        }

        // Introduction* (0/80)
        item {
            CharacterCountTextField(
                value = draft.introduction,
                onValueChange = { v -> onUpdateDraft { it.copy(introduction = v.take(RoleplayCharacterDraft.MAX_INTRO_CHARS)) } },
                label = "Introduction*",
                helper = "This will be displayed in the UI and not in the prompt, so it won't influence the character.",
                maxChars = RoleplayCharacterDraft.MAX_INTRO_CHARS,
                minLines = 2,
                maxLines = 3,
                testTag = "char_intro_input"
            )
        }

        // Rating* (Safe / Mature)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Rating*", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "Safe characters are safe for all ages. Mature characters may contain adult themes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    CharacterRating.entries.forEach { r ->
                        val selected = draft.rating == r
                        Surface(
                            onClick = { onUpdateDraft { it.copy(rating = r) } },
                            color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RadioButton(selected = selected, onClick = null)
                                Text(r.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }

        // Tags (max 6)
        item {
            val remaining = (RoleplayCharacterDraft.MAX_TAGS - draft.tags.size).coerceAtLeast(0)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tags", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Tags remaining: $remaining",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = tagInput,
                        onValueChange = { tagInput = it },
                        placeholder = { Text("Add a tag (e.g. Sci-Fi, Mystery)") },
                        singleLine = true,
                        enabled = remaining > 0,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            val cleaned = tagInput.trim().take(24)
                            if (cleaned.isNotEmpty() && !draft.tags.any { it.equals(cleaned, ignoreCase = true) }) {
                                onUpdateDraft { it.copy(tags = (it.tags + cleaned).take(RoleplayCharacterDraft.MAX_TAGS)) }
                                tagInput = ""
                            }
                        },
                        enabled = remaining > 0 && tagInput.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text("Add")
                    }
                }
                if (draft.tags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        draft.tags.forEach { tag ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                ) {
                                    Text(tag, style = MaterialTheme.typography.labelMedium)
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Remove $tag",
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable {
                                                onUpdateDraft { it.copy(tags = it.tags - tag) }
                                            }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Creator's Note (0/2000)
        item {
            CharacterCountTextField(
                value = draft.creatorsNote,
                onValueChange = { v -> onUpdateDraft { it.copy(creatorsNote = v.take(RoleplayCharacterDraft.MAX_CREATORS_NOTE_CHARS)) } },
                label = "Creator's Note",
                helper = "Use this to tell others about best-practices, recommendations, or anything else you think is important as people chat with your character.",
                maxChars = RoleplayCharacterDraft.MAX_CREATORS_NOTE_CHARS,
                minLines = 3,
                maxLines = 6
            )
        }

        item {
            Button(
                onClick = onNextStep,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_next_step1_btn")
            ) {
                Text("Next: Build Character")
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildCharacterStep(
    draft: RoleplayCharacterDraft,
    onUpdateDraft: ((RoleplayCharacterDraft) -> RoleplayCharacterDraft) -> Unit,
    onImportLorebook: () -> Unit,
    onPrevStep: () -> Unit,
    onNextStep: () -> Unit
) {
    var visualDialogueMode by remember { mutableStateOf(true) }
    var rawDialogueDraft by remember(draft.id) {
        mutableStateOf(RoleplayPromptEngine.formatExampleDialoguesRaw(draft.exampleDialogues))
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Step 2: Build Your Character",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Use '{{char}}' to refer to the character and '{{user}}' for the user — LocalMind AI replaces these magic strings automatically with the character name and your persona name.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Name*
        item {
            CharacterCountTextField(
                value = draft.realName,
                onValueChange = { v -> onUpdateDraft { it.copy(realName = v.take(RoleplayCharacterDraft.MAX_NAME_CHARS)) } },
                label = "Name*",
                helper = "The character's real name. Can include both first and last names.",
                maxChars = RoleplayCharacterDraft.MAX_NAME_CHARS,
                singleLine = true,
                testTag = "char_real_name_input"
            )
        }

        // Gender
        item {
            val presetGenders = listOf("Male", "Female", "Non-binary", "Custom")
            val isCustom = draft.gender !in listOf("Male", "Female", "Non-binary")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gender", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presetGenders.forEach { g ->
                        val selected = if (g == "Custom") isCustom else draft.gender == g
                        FilterChip(
                            selected = selected,
                            onClick = {
                                if (g == "Custom") {
                                    if (!isCustom) onUpdateDraft { it.copy(gender = "Other") }
                                } else {
                                    onUpdateDraft { it.copy(gender = g) }
                                }
                            },
                            label = { Text(g) }
                        )
                    }
                }
                AnimatedVisibility(visible = isCustom) {
                    OutlinedTextField(
                        value = draft.gender,
                        onValueChange = { v -> onUpdateDraft { it.copy(gender = v.take(40)) } },
                        label = { Text("Custom Gender") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Description (0/65536)
        item {
            CharacterCountTextField(
                value = draft.description,
                onValueChange = { v -> onUpdateDraft { it.copy(description = v.take(RoleplayCharacterDraft.MAX_DESCRIPTION_CHARS)) } },
                label = "Description",
                helper = "Detailed backstory, appearance, and character definition (SillyTavern description).",
                maxChars = RoleplayCharacterDraft.MAX_DESCRIPTION_CHARS,
                minLines = 3,
                maxLines = 9,
                testTag = "char_description_input"
            )
        }

        // Personality* (0/32768)
        item {
            CharacterCountTextField(
                value = draft.personality,
                onValueChange = { v -> onUpdateDraft { it.copy(personality = v.take(RoleplayCharacterDraft.MAX_PERSONALITY_STORAGE_CHARS)) } },
                label = "Personality*",
                helper = "Describe the character's persona here.",
                maxChars = RoleplayCharacterDraft.MAX_PERSONALITY_STORAGE_CHARS,
                minLines = 4,
                maxLines = 9,
                testTag = "char_personality_input"
            )
        }

        // Scenario* (0/2200)
        item {
            CharacterCountTextField(
                value = draft.scenario,
                onValueChange = { v -> onUpdateDraft { it.copy(scenario = v.take(RoleplayCharacterDraft.MAX_SCENARIO_CHARS)) } },
                label = "Scenario*",
                helper = "The circumstances and context of the conversation.",
                maxChars = RoleplayCharacterDraft.MAX_SCENARIO_CHARS,
                minLines = 3,
                maxLines = 7,
                testTag = "char_scenario_input"
            )
        }

        // Example Dialogues
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Example Dialogues", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Set the stage with a short conversation snippet. Do not delete the hashtags. Add the User message first, then Character.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (visualDialogueMode) {
                                    rawDialogueDraft = RoleplayPromptEngine.formatExampleDialoguesRaw(draft.exampleDialogues)
                                } else {
                                    val parsed = RoleplayPromptEngine.parseExampleDialoguesRaw(rawDialogueDraft)
                                    onUpdateDraft { it.copy(exampleDialogues = parsed) }
                                }
                                visualDialogueMode = !visualDialogueMode
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(if (visualDialogueMode) "Show Raw View" else "Show Visual View")
                        }
                        OutlinedButton(
                            onClick = {
                                val next = draft.exampleDialogues + ExampleDialogueTurn()
                                onUpdateDraft { it.copy(exampleDialogues = next) }
                                if (!visualDialogueMode) {
                                    rawDialogueDraft = RoleplayPromptEngine.formatExampleDialoguesRaw(next)
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }

                    if (visualDialogueMode) {
                        if (draft.exampleDialogues.isEmpty()) {
                            Text(
                                "No example dialogue turns yet. Tap + Add to add one.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            draft.exampleDialogues.forEachIndexed { idx, turn ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Turn ${idx + 1}", style = MaterialTheme.typography.labelMedium)
                                            IconButton(
                                                onClick = {
                                                    val next = draft.exampleDialogues.toMutableList().apply { removeAt(idx) }
                                                    onUpdateDraft { it.copy(exampleDialogues = next) }
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove turn", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        OutlinedTextField(
                                            value = turn.user,
                                            onValueChange = { u ->
                                                val next = draft.exampleDialogues.toMutableList().apply {
                                                    this[idx] = turn.copy(user = u)
                                                }
                                                onUpdateDraft { it.copy(exampleDialogues = next) }
                                            },
                                            label = { Text("# {{user}}:") },
                                            minLines = 1,
                                            maxLines = 3,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = turn.character,
                                            onValueChange = { c ->
                                                val next = draft.exampleDialogues.toMutableList().apply {
                                                    this[idx] = turn.copy(character = c)
                                                }
                                                onUpdateDraft { it.copy(exampleDialogues = next) }
                                            },
                                            label = { Text("# {{char}}:") },
                                            minLines = 2,
                                            maxLines = 4,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = rawDialogueDraft,
                            onValueChange = { raw ->
                                rawDialogueDraft = raw
                                val parsed = RoleplayPromptEngine.parseExampleDialoguesRaw(raw)
                                onUpdateDraft { it.copy(exampleDialogues = parsed) }
                            },
                            placeholder = { Text("# {{user}}: Hey there.\n# {{char}}: *looks up* Hello, {{user}}.") },
                            minLines = 5,
                            maxLines = 10,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // First Message* (0/2200)
        item {
            CharacterCountTextField(
                value = draft.firstMessage,
                onValueChange = { v -> onUpdateDraft { it.copy(firstMessage = v.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS)) } },
                label = "First Message*",
                helper = "This is the first message from your character. Longer first messages encourage longer replies.",
                maxChars = RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS,
                minLines = 4,
                maxLines = 8,
                testTag = "char_first_message_input"
            )
        }

        // Alternate First Messages
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Alternate First Messages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Optionally add alternate opening greetings you can cycle through when starting a roleplay chat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    draft.alternateFirstMessages.forEachIndexed { idx, alt ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = alt,
                                onValueChange = { v ->
                                    val next = draft.alternateFirstMessages.toMutableList().apply {
                                        this[idx] = v.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS)
                                    }
                                    onUpdateDraft { it.copy(alternateFirstMessages = next) }
                                },
                                label = { Text("Alternate Greeting ${idx + 1}") },
                                minLines = 2,
                                maxLines = 5,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    val next = draft.alternateFirstMessages.toMutableList().apply { removeAt(idx) }
                                    onUpdateDraft { it.copy(alternateFirstMessages = next) }
                                }
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove alternate greeting")
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            onUpdateDraft { it.copy(alternateFirstMessages = it.alternateFirstMessages + "") }
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Alternate First Message")
                    }
                }
            }
        }

        // Lorebook
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Lorebook", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Information that is dynamically inserted into the model prompt. If a key (case insensitive) appears in recent chat history, its value is included automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onUpdateDraft { it.copy(lorebook = it.lorebook + LorebookEntry()) }
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add Entry")
                        }
                        OutlinedButton(
                            onClick = onImportLorebook,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.testTag("import_lorebook_btn")
                        ) {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import Lorebook")
                        }
                        if (draft.lorebook.isNotEmpty()) {
                            TextButton(
                                onClick = { onUpdateDraft { it.copy(lorebook = emptyList()) } }
                            ) {
                                Text("Delete all")
                            }
                        }
                    }

                    draft.lorebook.forEachIndexed { idx, entry ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Lore Entry ${idx + 1}", style = MaterialTheme.typography.labelMedium)
                                    IconButton(
                                        onClick = {
                                            val next = draft.lorebook.toMutableList().apply { removeAt(idx) }
                                            onUpdateDraft { it.copy(lorebook = next) }
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete lore entry", modifier = Modifier.size(16.dp))
                                    }
                                }
                                OutlinedTextField(
                                    value = entry.key,
                                    onValueChange = { k ->
                                        val next = draft.lorebook.toMutableList().apply { this[idx] = entry.copy(key = k) }
                                        onUpdateDraft { it.copy(lorebook = next) }
                                    },
                                    label = { Text("Keys (comma-separated)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = entry.value,
                                    onValueChange = { v ->
                                        val next = draft.lorebook.toMutableList().apply { this[idx] = entry.copy(value = v) }
                                        onUpdateDraft { it.copy(lorebook = next) }
                                    },
                                    label = { Text("Lore Value") },
                                    minLines = 2,
                                    maxLines = 5,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onPrevStep,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Back: Step 1")
                }
                Button(
                    onClick = onNextStep,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("studio_next_step2_btn")
                ) {
                    Text("Next: LLM Settings")
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun LlmSettingsStep(
    draft: RoleplayCharacterDraft,
    onUpdateDraft: ((RoleplayCharacterDraft) -> RoleplayCharacterDraft) -> Unit,
    onPrevStep: () -> Unit,
    onSave: () -> Unit
) {
    val previewPrompt = remember(draft) {
        RoleplayPromptEngine.buildEffectiveSystemPrompt(draft, "User", emptyList())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Step 3: Configure LLM Settings",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Customize the instruction template sent to your offline LiteRT-LM model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("System Prompt*", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        TextButton(
                            onClick = {
                                onUpdateDraft { it.copy(systemPrompt = RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT) }
                            }
                        ) {
                            Text("Reset Default")
                        }
                    }
                    OutlinedTextField(
                        value = draft.systemPrompt,
                        onValueChange = { v -> onUpdateDraft { it.copy(systemPrompt = v) } },
                        minLines = 5,
                        maxLines = 9,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("char_system_prompt_input")
                    )
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Post-History Instructions",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Optional instructions injected after recent chat history (imported from SillyTavern cards if present).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = draft.postHistoryInstructions,
                        onValueChange = { v ->
                            onUpdateDraft {
                                it.copy(postHistoryInstructions = v.take(RoleplayCharacterDraft.MAX_POST_HISTORY_CHARS))
                            }
                        },
                        minLines = 3,
                        maxLines = 7,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("char_post_history_input")
                    )
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Compiled Roleplay Prompt Preview",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = previewPrompt.take(1200) + if (previewPrompt.length > 1200) "…" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onPrevStep,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Back: Step 2")
                }
                Button(
                    onClick = onSave,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("studio_final_save_btn")
                ) {
                    Text("Save Character")
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun CharacterCountTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    helper: String,
    maxChars: Int,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
    testTag: String? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            helper,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(2.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
        )
        Text(
            text = "Characters: ${value.length}/$maxChars",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MediaPreviewBox(
    path: String?,
    placeholderLabel: String,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            when {
                path == null -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Image,
                            contentDescription = placeholderLabel,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            placeholderLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                path.endsWith(".mp4", ignoreCase = true) -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = "MP4 Avatar", modifier = Modifier.size(24.dp))
                        Text("MP4", style = MaterialTheme.typography.labelSmall)
                    }
                }
                else -> {
                    AsyncImage(
                        model = File(path),
                        contentDescription = placeholderLabel,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
            }
        }
    }
}
