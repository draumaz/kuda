package xyz.draumaz.kuda.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun ConnectionField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    token: Boolean = false,
    placeholder: String? = null,
) {
    val context = LocalContext.current
    val label = if (token) "Bearer Token" else "Server URL"
    var revealed by remember { mutableStateOf(false) }
    if (token) {
        LifecycleResumeEffect(Unit) {
            onPauseOrDispose { revealed = false }
        }
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint, maxLines = 1) } },
        singleLine = true,
        shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(keyboardType = if (token) KeyboardType.Password else KeyboardType.Uri),
        visualTransformation = if (token && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = {
            Row {
                if (token) {
                    IconButton(onClick = { revealed = !revealed }) {
                        Icon(
                            if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            if (revealed) "Hide bearer token" else "Show bearer token",
                        )
                    }
                }
                IconButton(
                    enabled = value.isNotBlank(),
                    onClick = {
                        val clip = ClipData.newPlainText(label, value)
                        if (token) {
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@IconButton
                        clipboard.setPrimaryClip(clip)
                        if (Build.VERSION.SDK_INT < 33) {
                            Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Icon(Icons.Rounded.ContentCopy, "Copy $label")
                }
            }
        },
    )
}
