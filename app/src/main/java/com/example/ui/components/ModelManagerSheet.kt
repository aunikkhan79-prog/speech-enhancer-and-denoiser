package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.audio.ExecutionBackend
import com.example.audio.ModelRegistryState
import com.example.audio.ModelSlot
import com.example.audio.ModelSlotInfo
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.SignalEnhancedDark

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerSheet(
    modelState: ModelRegistryState,
    onDismiss: () -> Unit,
    onImportSlot: (ModelSlot) -> Unit,
    onAttachSidecar: (ModelSlot) -> Unit,
    onRemoveSlot: (ModelSlot) -> Unit,
    onChangeBackend: (ExecutionBackend, Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.model_manager_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                Text(
                    text = modelState.activeBackendLabel,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (modelState.isImporting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "ONNX মডেল ক্যাশ করা হচ্ছে এবং টেনসর যাচাই চলছে...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Helpful repo guide
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            ) {
                Text(
                    text = "APK ছোট রাখতে মডেল বান্ডেল করা হয়নি। github.com/ysharma3501/LavaSR থেকে এক্সপোর্ট করা .onnx ফাইল (এবং থাকলে .onnx.data ফাইল একসাথে) একবার ইমপোর্ট করলেই লোকাল স্টোরেজে ক্যাশ হয়ে থাকবে।",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }

            // Slot cards
            ModelSlotCard(
                slot = ModelSlot.ENHANCER,
                info = modelState.enhancer,
                onImport = { onImportSlot(ModelSlot.ENHANCER) },
                onAttachSidecar = { onAttachSidecar(ModelSlot.ENHANCER) },
                onRemove = { onRemoveSlot(ModelSlot.ENHANCER) }
            )

            ModelSlotCard(
                slot = ModelSlot.SPEC_HEAD,
                info = modelState.specHead,
                onImport = { onImportSlot(ModelSlot.SPEC_HEAD) },
                onAttachSidecar = { onAttachSidecar(ModelSlot.SPEC_HEAD) },
                onRemove = { onRemoveSlot(ModelSlot.SPEC_HEAD) }
            )

            ModelSlotCard(
                slot = ModelSlot.DENOISER,
                info = modelState.denoiser,
                onImport = { onImportSlot(ModelSlot.DENOISER) },
                onAttachSidecar = { onAttachSidecar(ModelSlot.DENOISER) },
                onRemove = { onRemoveSlot(ModelSlot.DENOISER) }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Execution provider selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "ONNX রানটাইম ইঞ্জিন",
                    style = MaterialTheme.typography.titleSmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExecutionBackend.entries.forEach { backend ->
                        FilterChip(
                            selected = modelState.backend == backend,
                            onClick = { onChangeBackend(backend, modelState.cpuThreads) },
                            label = { Text(backend.labelBn, fontSize = 12.sp) },
                            modifier = Modifier.testTag("backend_${backend.name.lowercase()}")
                        )
                    }
                }
            }

            // CPU Thread count selector (4 GB RAM safe range 1..4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "CPU থ্রেড সংখ্যা (৪ GB RAM-এর জন্য ২ recommended)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3, 4).forEach { count ->
                        FilterChip(
                            selected = modelState.cpuThreads == count,
                            onClick = { onChangeBackend(modelState.backend, count) },
                            label = { Text("$count", fontFamily = JetBrainsMono) }
                        )
                    }
                }
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("close_model_sheet_button")
            ) {
                Text(stringResource(R.string.close))
            }
        }
    }
}

@Composable
private fun ModelSlotCard(
    slot: ModelSlot,
    info: ModelSlotInfo?,
    onImport: () -> Unit,
    onAttachSidecar: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (info != null) SignalEnhancedDark.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (info != null) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = "লোড হয়েছে",
                                tint = SignalEnhancedDark,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = slot.titleBn,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = slot.subtitleBn,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (info != null) {
                    IconButton(onClick = onRemove) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "মডেল মুছুন",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (info != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "${info.fileName} • ${formatFileSize(info.sizeBytes)}",
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "মোড: ${info.detectedModeLabel}" +
                                if (info.hasExternalData) " (+ .data)" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = SignalEnhancedDark
                        )
                        info.inputs.firstOrNull()?.let { tensor ->
                            Text(
                                text = "in: ${tensor.name} ${tensor.formattedShape()}",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        info.outputs.firstOrNull()?.let { tensor ->
                            Text(
                                text = "out: ${tensor.name} ${tensor.formattedShape()}",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onImport,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("import_${slot.filePrefix}_button")
                ) {
                    Icon(
                        Icons.Rounded.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (info == null) "ইমপোর্ট করুন" else "পরিবর্তন")
                }

                if (info != null && !info.hasExternalData && slot != ModelSlot.DENOISER) {
                    OutlinedButton(
                        onClick = onAttachSidecar,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AddCircleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(".data", fontFamily = JetBrainsMono, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
