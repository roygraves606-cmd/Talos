package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.character.CharacterMediaSlot
import com.example.character.CharacterRating
import com.example.character.RoleplayCharacterDraft
import com.example.character.StagedCharacterCardImport
import com.example.character.toDraft
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.RoleplayCharacterEntity
import com.example.inference.InferenceRuntimeState
import com.example.ui.CharacterStudioUiState
import com.example.ui.components.StatusDotPill
import java.io.File

@Composable
fun CharactersScreen(
    characters: List<RoleplayCharacterEntity>,
    studioState: CharacterStudioUiState,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    onOpenNewStudio: () -> Unit,
    onEditCharacter: (RoleplayCharacterEntity) -> Unit,
    onDeleteCharacter: (RoleplayCharacterEntity) -> Unit,
    onStartRoleplayChat: (RoleplayCharacterEntity) -> Unit,
    onCallCharacter: (RoleplayCharacterEntity) -> Unit = {},
    onCloseStudio: () -> Unit,
    onSetStep: (Int) -> Unit,
    onUpdateDraft: ((RoleplayCharacterDraft) -> RoleplayCharacterDraft) -> Unit,
    onClearDraft: () -> Unit,
    onSaveCharacter: () -> Unit,
    onOpenGenerateModal: () -> Unit,
    onDismissGenerateModal: () -> Unit,
    onAutoGenerateWithAi: (String, String, String, CharacterRating) -> Unit,
    onPickMedia: (Uri, CharacterMediaSlot) -> Unit,
    onPickGalleryMedia: (List<Uri>) -> Unit,
    onRemoveGalleryImage: (String) -> Unit,
    onImportLorebook: (Uri) -> Unit,
    onImportCharacterPng: (Uri) -> Unit,
    onConfirmImportCharacterPng: (String) -> Unit,
    onDismissImportCharacterPng: () -> Unit
) {
    BackHandler(enabled = studioState.isEditing) {
        onCloseStudio()
    }

    val pngCardPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportCharacterPng(uri)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("characters_screen")
    ) {
        AnimatedContent(
            targetState = studioState.isEditing,
            transitionSpec = {
                fadeIn(tween(200)) togetherWith fadeOut(tween(150))
            },
            label = "characters_library_or_studio"
        ) { editing ->
            if (editing) {
                CharacterStudioContent(
                    studioState = studioState,
                    onCloseStudio = onCloseStudio,
                    onSetStep = onSetStep,
                    onUpdateDraft = onUpdateDraft,
                    onClearDraft = onClearDraft,
                    onSave = onSaveCharacter,
                    onOpenGenerateModal = onOpenGenerateModal,
                    onPickMedia = onPickMedia,
                    onPickGalleryMedia = onPickGalleryMedia,
                    onRemoveGalleryImage = onRemoveGalleryImage,
                    onImportLorebook = onImportLorebook
                )
            } else {
                CharacterLibraryContent(
                    characters = characters,
                    isParsingCardPng = studioState.isParsingCardPng,
                    onCreateCharacter = onOpenNewStudio,
                    onOpenGenerateModal = onOpenGenerateModal,
                    onLaunchPngImport = { pngCardPicker.launch(arrayOf("image/png")) },
                    onEditCharacter = onEditCharacter,
                    onDeleteCharacter = onDeleteCharacter,
                    onStartChat = onStartRoleplayChat,
                    onCallCharacter = onCallCharacter
                )
            }
        }

        if (studioState.showGenerateModal) {
            GenerateCharacterModal(
                studioState = studioState,
                downloadedModels = downloadedModels,
                inferenceState = inferenceState,
                onDismiss = onDismissGenerateModal,
                onGenerate = onAutoGenerateWithAi
            )
        }

        if (studioState.isParsingCardPng) {
            Dialog(onDismissRequest = {}) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.testTag("import_card_loading_dialog")
                ) {
                    Row(
                        modifier = Modifier.padding(22.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Reading Character Card",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Inspecting PNG metadata chunks locally…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        studioState.stagedCardImport?.let { staged ->
            ImportCharacterCardConfirmationDialog(
                staged = staged,
                onConfirm = onConfirmImportCharacterPng,
                onDismiss = onDismissImportCharacterPng
            )
        }

        studioState.cardImportError?.let { err ->
            AlertDialog(
                onDismissRequest = onDismissImportCharacterPng,
                title = { Text("Character Card Import Failed") },
                text = { Text(err) },
                confirmButton = {
                    Button(
                        onClick = {
                            onDismissImportCharacterPng()
                            pngCardPicker.launch(arrayOf("image/png"))
                        }
                    ) {
                        Text("Choose Another PNG")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissImportCharacterPng) {
                        Text("Dismiss")
                    }
                },
                modifier = Modifier.testTag("import_card_error_dialog")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterLibraryContent(
    characters: List<RoleplayCharacterEntity>,
    isParsingCardPng: Boolean,
    onCreateCharacter: () -> Unit,
    onOpenGenerateModal: () -> Unit,
    onLaunchPngImport: () -> Unit,
    onEditCharacter: (RoleplayCharacterEntity) -> Unit,
    onDeleteCharacter: (RoleplayCharacterEntity) -> Unit,
    onStartChat: (RoleplayCharacterEntity) -> Unit,
    onCallCharacter: (RoleplayCharacterEntity) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var ratingFilter by remember { mutableStateOf<String>("All") }
    var pendingDelete by remember { mutableStateOf<RoleplayCharacterEntity?>(null) }

    val filtered = remember(characters, searchQuery, ratingFilter) {
        val q = searchQuery.trim().lowercase()
        characters.filter { entity ->
            val ratingMatch = ratingFilter == "All" || entity.rating.equals(ratingFilter, ignoreCase = true)
            val queryMatch = q.isEmpty() ||
                entity.displayName.lowercase().contains(q) ||
                entity.realName.lowercase().contains(q) ||
                entity.introduction.lowercase().contains(q) ||
                entity.tagsJson.lowercase().contains(q)
            ratingMatch && queryMatch
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val columns = if (maxWidth >= 600.dp) 2 else 1
        val rows = remember(filtered, columns) { filtered.chunked(columns) }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Characters", style = MaterialTheme.typography.headlineSmall)
                            Text(
                                "Offline local roleplay personas & lorebooks",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenGenerateModal,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("ai_generate_character_btn")
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("AI Gen")
                            }
                            Button(
                                onClick = onCreateCharacter,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("create_character_btn")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Create")
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onLaunchPngImport,
                        enabled = !isParsingCardPng,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_character_png_btn")
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import Character Card (.png)")
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search characters, tags, or blurbs…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("character_search_input")
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "Safe", "Mature").forEach { filter ->
                        FilterChip(
                            selected = ratingFilter == filter,
                            onClick = { ratingFilter = filter },
                            label = { Text(filter) }
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Default.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(34.dp)
                            )
                            Text(
                                text = if (characters.isEmpty()) "No Roleplay Characters Yet" else "No Matching Characters",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (characters.isEmpty()) {
                                    "Create a character manually across 3 steps, import a SillyTavern lorebook, or let your local LiteRT-LM model generate one from a short idea."
                                } else {
                                    "Try clearing your search or switching the rating filter."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (characters.isEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(
                                        onClick = onOpenGenerateModal,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("AI Generate")
                                    }
                                    Button(
                                        onClick = onCreateCharacter,
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Create")
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                items(rows, key = { row -> row.joinToString("_") { it.id.toString() } }) { rowItems ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(
                                fadeInSpec = tween(220),
                                fadeOutSpec = tween(150),
                                placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                            ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        rowItems.forEach { entity ->
                            CharacterLibraryCard(
                                entity = entity,
                                onChat = { onStartChat(entity) },
                                onCall = { onCallCharacter(entity) },
                                onEdit = { onEditCharacter(entity) },
                                onDelete = { pendingDelete = entity },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (rowItems.size < columns) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete Character") },
            text = { Text("Remove \"${target.displayName}\" and its local avatar/gallery assets? Existing chat logs remain unaffected.") },
            confirmButton = {
                Button(onClick = {
                    onDeleteCharacter(target)
                    pendingDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterLibraryCard(
    entity: RoleplayCharacterEntity,
    onChat: () -> Unit,
    onCall: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val draft = remember(entity) { entity.toDraft() }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
            .clickable { onChat() }
            .testTag("character_card_${entity.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CharacterAvatarThumb(
                    name = entity.displayName,
                    avatarPath = entity.avatarPath,
                    modifier = Modifier.size(56.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = entity.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = entity.rating,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "${entity.gender}${if (draft.lorebook.isNotEmpty()) " · ${draft.lorebook.size} lore" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (entity.introduction.isNotBlank()) {
                Text(
                    text = entity.introduction,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (draft.tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    draft.tags.take(4).forEach { tag ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = tag,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (draft.tags.size > 4) {
                        Text(
                            text = "+${draft.tags.size - 4}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onChat,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_character_btn_${entity.id}")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Chat")
                }
                OutlinedButton(
                    onClick = onCall,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("call_character_btn_${entity.id}")
                ) {
                    Icon(
                        Icons.Default.Call,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("Call", color = MaterialTheme.colorScheme.primary)
                }
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag("edit_character_btn_${entity.id}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit ${entity.displayName}", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_character_btn_${entity.id}")
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "Delete ${entity.displayName}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CharacterAvatarThumb(
    name: String,
    avatarPath: String?,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            when {
                avatarPath != null && avatarPath.endsWith(".mp4", ignoreCase = true) -> {
                    Icon(
                        Icons.Default.Videocam,
                        contentDescription = name,
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                avatarPath != null && File(avatarPath).exists() -> {
                    AsyncImage(
                        model = File(avatarPath),
                        contentDescription = name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                    )
                }
                else -> {
                    val initials = name.trim()
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .take(2)
                        .joinToString("") { it.first().uppercaseChar().toString() }
                        .ifBlank { "?" }
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenerateCharacterModal(
    studioState: CharacterStudioUiState,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    onDismiss: () -> Unit,
    onGenerate: (String, String, String, CharacterRating) -> Unit
) {
    var seedName by remember { mutableStateOf(studioState.draft.displayName) }
    var description by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf(studioState.draft.gender.ifBlank { "Non-binary" }) }
    var rating by remember { mutableStateOf(studioState.draft.rating) }

    val modelBadgeLabel = when {
        inferenceState.isReady && inferenceState.activeModel != null ->
            "Local AI · ${inferenceState.activeModel.displayName}"
        downloadedModels.isNotEmpty() ->
            "Auto-load · ${downloadedModels.first().displayName}"
        else ->
            "No local .litertlm model downloaded"
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .padding(18.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .testTag("generate_character_modal")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Generate Character",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = onDismiss,
                        enabled = !studioState.isGeneratingAi
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                StatusDotPill(
                    label = modelBadgeLabel,
                    active = inferenceState.isReady || downloadedModels.isNotEmpty()
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Name", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "The character's name. Can include both first and last names.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = seedName,
                        onValueChange = { seedName = it.take(RoleplayCharacterDraft.MAX_NAME_CHARS) },
                        placeholder = { Text("Optional (leave blank for AI to invent)") },
                        singleLine = true,
                        enabled = !studioState.isGeneratingAi,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gen_modal_name_input")
                    )
                    Text(
                        "Characters: ${seedName.length}/${RoleplayCharacterDraft.MAX_NAME_CHARS}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Description*", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Describe the character you want to create. The downloaded local AI will expand this into personality, scenario, example dialogues, first messages, and lorebook entries.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it.take(RoleplayCharacterDraft.MAX_SEED_DESCRIPTION_CHARS) },
                        placeholder = { Text("e.g., A quiet clockmaker on a floating orbital station who repairs lost memories…") },
                        minLines = 3,
                        maxLines = 6,
                        enabled = !studioState.isGeneratingAi,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gen_modal_desc_input")
                    )
                    Text(
                        "Characters: ${description.length}/${RoleplayCharacterDraft.MAX_SEED_DESCRIPTION_CHARS}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Gender", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("Male", "Female", "Non-binary").forEach { g ->
                            val selected = gender == g
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !studioState.isGeneratingAi) { gender = g }
                                    .padding(end = 6.dp)
                            ) {
                                RadioButton(selected = selected, onClick = { if (!studioState.isGeneratingAi) gender = g })
                                Text(g, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Rating", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CharacterRating.entries.forEach { r ->
                            FilterChip(
                                selected = rating == r,
                                onClick = { if (!studioState.isGeneratingAi) rating = r },
                                label = { Text(r.label) }
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = studioState.aiGenerateError != null) {
                    studioState.aiGenerateError?.let { err ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                Button(
                    onClick = { onGenerate(seedName, description, gender, rating) },
                    enabled = description.isNotBlank() && !studioState.isGeneratingAi && downloadedModels.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("confirm_ai_generate_btn")
                ) {
                    if (studioState.isGeneratingAi) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Generating on Device…")
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Generate Character")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportCharacterCardConfirmationDialog(
    staged: StagedCharacterCardImport,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val parsed = staged.parsedCard
    val draft = parsed.draft
    var customDisplayName by remember(staged.stagedPngPath) {
        mutableStateOf(draft.displayName)
    }

    val shortDesc = remember(draft) {
        draft.description.ifBlank { draft.personality }
            .ifBlank { draft.introduction }
            .trim()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .padding(18.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .testTag("import_card_confirmation_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Confirm Character Import",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                // Embedded PNG Portrait + Core Identity
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.size(width = 88.dp, height = 112.dp)
                    ) {
                        AsyncImage(
                            model = File(staged.stagedPngPath),
                            contentDescription = parsed.originalName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(16.dp))
                                .testTag("import_card_portrait")
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = parsed.originalName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = "${parsed.spec.label} · ${parsed.sourceChunkType}:${parsed.sourceKeyword}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            text = "Offline PNG · Original image preserved",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (parsed.duplicateOfName != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "A character named \"${parsed.duplicateOfName}\" already exists. Saving as \"${draft.displayName}\" so nothing is overwritten.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = customDisplayName,
                    onValueChange = { customDisplayName = it.take(RoleplayCharacterDraft.MAX_NAME_CHARS) },
                    label = { Text("Saved Character Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("import_card_display_name_input")
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Description Preview",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (shortDesc.isNotBlank()) {
                                shortDesc.take(360) + if (shortDesc.length > 360) "…" else ""
                            } else {
                                "No description text provided."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val badges = buildList {
                        add(draft.rating.label)
                        if (draft.tags.isNotEmpty()) add("${draft.tags.size} tag(s)")
                        if (draft.lorebook.isNotEmpty()) add("${draft.lorebook.size} lore")
                        if (draft.alternateFirstMessages.isNotEmpty()) add("${draft.alternateFirstMessages.size} alt greetings")
                        if (draft.exampleDialogues.isNotEmpty()) add("${draft.exampleDialogues.size} examples")
                    }
                    badges.forEach { badge ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_import_card_btn")
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = { onConfirm(customDisplayName) },
                        enabled = customDisplayName.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("confirm_import_card_btn")
                    ) {
                        Text("Confirm Import")
                    }
                }
            }
        }
    }
}
