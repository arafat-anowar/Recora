package com.arafat.recora.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.arafat.recora.capture.AudioMode
import com.arafat.recora.service.RecordingService

class PromptActivity : ComponentActivity() {

    private lateinit var projectionManager: MediaProjectionManager
    private var selectedAudioMode: AudioMode = AudioMode.MEDIA_SOUNDS

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val micGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: true
        val notifGranted = permissions[Manifest.permission.POST_NOTIFICATIONS] ?: true

        if (selectedAudioMode == AudioMode.MEDIA_AND_MIC && !micGranted) {
            Toast.makeText(this, "Microphone permission required for mic recording", Toast.LENGTH_SHORT).show()
            finish()
            return@registerForActivityResult
        }

        launchMediaProjectionConsent()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_START
                putExtra(RecordingService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RecordingService.EXTRA_RESULT_DATA, result.data)
                putExtra(RecordingService.EXTRA_AUDIO_MODE, selectedAudioMode.id)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val prefs = getSharedPreferences("recora_prefs", Context.MODE_PRIVATE)
        val savedModeId = prefs.getString("audio_mode", AudioMode.MEDIA_SOUNDS.id)
        selectedAudioMode = AudioMode.fromId(savedModeId)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SoundSelectionDialog(
                    initialMode = selectedAudioMode,
                    onDismiss = { finish() },
                    onStart = { mode ->
                        selectedAudioMode = mode
                        prefs.edit().putString("audio_mode", mode.id).apply()
                        checkAndRequestPermissions()
                    }
                )
            }
        }
    }

    private fun checkAndRequestPermissions() {
        val permissionsToRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (selectedAudioMode == AudioMode.MEDIA_AND_MIC) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.RECORD_AUDIO)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            launchMediaProjectionConsent()
        }
    }

    private fun launchMediaProjectionConsent() {
        val intent = projectionManager.createScreenCaptureIntent(
            MediaProjectionConfig.createConfigForDefaultDisplay()
        )
        projectionLauncher.launch(intent)
    }
}

@Composable
fun SoundSelectionDialog(
    initialMode: AudioMode,
    onDismiss: () -> Unit,
    onStart: (AudioMode) -> Unit
) {
    var selectedMode by remember { mutableStateOf(initialMode) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(320.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF1E222B))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(28.dp))
                .clickable(enabled = false) {}
                .padding(24.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Start recording?",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Text(
                    text = "Sound settings",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.6f)
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AudioModeOption(
                        mode = AudioMode.NO_SOUND,
                        title = "No sound",
                        icon = Icons.AutoMirrored.Rounded.VolumeOff,
                        isSelected = selectedMode == AudioMode.NO_SOUND,
                        onSelect = { selectedMode = AudioMode.NO_SOUND }
                    )

                    AudioModeOption(
                        mode = AudioMode.MEDIA_SOUNDS,
                        title = "Media sounds",
                        icon = Icons.Rounded.GraphicEq,
                        isSelected = selectedMode == AudioMode.MEDIA_SOUNDS,
                        onSelect = { selectedMode = AudioMode.MEDIA_SOUNDS }
                    )

                    AudioModeOption(
                        mode = AudioMode.MEDIA_AND_MIC,
                        title = "Media sounds and mic",
                        icon = Icons.Rounded.Mic,
                        isSelected = selectedMode == AudioMode.MEDIA_AND_MIC,
                        onSelect = { selectedMode = AudioMode.MEDIA_AND_MIC }
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White.copy(alpha = 0.8f))
                    ) {
                        Text(text = "Cancel", fontSize = 15.sp)
                    }

                    Button(
                        onClick = { onStart(selectedMode) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(text = "Start", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioModeOption(
    mode: AudioMode,
    title: String,
    icon: ImageVector,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val bgColor = if (isSelected) Color(0xFF2196F3).copy(alpha = 0.2f) else Color(0x1AFFFFFF)
    val borderColor = if (isSelected) Color(0xFF2196F3) else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable { onSelect() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) Color(0xFF2196F3) else Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = Color.White
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2196F3)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
