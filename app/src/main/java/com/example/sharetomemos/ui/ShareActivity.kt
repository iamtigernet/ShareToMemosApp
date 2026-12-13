package com.example.sharetomemos.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.sharetomemos.data.MemosPrefs
import com.example.sharetomemos.network.MemosClient
import kotlinx.coroutines.launch

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = MemosPrefs(this)

        val sharedText = when (intent?.action) {
            Intent.ACTION_SEND -> {
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                when {
                    subject.isNotEmpty() && text.isNotEmpty() && !text.contains(subject) -> "$subject\n\n$text"
                    text.isNotEmpty() -> text
                    else -> subject
                }
            }
            else -> ""
        }

        val initialContent = buildString {
            append(sharedText)
            val tags = prefs.defaultTags.trim()
            if (tags.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(tags)
            }
        }

        val hasXLink = sharedText.contains("x.com/") || sharedText.contains("twitter.com/")

        setContent {
            MaterialTheme {
                ShareDialogOverlay(
                    initialContent = initialContent,
                    hasXLink = hasXLink,
                    autoExpandX = prefs.autoExpandXPost,
                    defaultTags = prefs.defaultTags,
                    onExpandX = { current ->
                        MemosClient.tryExpandXPost(current)
                    },
                    onSend = { content ->
                        val res = MemosClient.createMemo(prefs, content)
                        if (res.success) {
                            Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                            finish()
                        }
                        res.message
                    },
                    onCancel = { finish() }
                )
            }
        }
    }
}

@Composable
private fun ShareDialogOverlay(
    initialContent: String,
    hasXLink: Boolean,
    autoExpandX: Boolean,
    defaultTags: String,
    onExpandX: suspend (String) -> String?,
    onSend: suspend (String) -> String,
    onCancel: () -> Unit
) {
    var content by remember { mutableStateOf(initialContent) }
    var sending by remember { mutableStateOf(false) }
    var expanding by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (hasXLink && autoExpandX) {
            expanding = true
            errorMsg = null
            val expanded = onExpandX(content)
            expanding = false
            if (expanded != null) {
                val tags = defaultTags.trim()
                content = if (tags.isNotEmpty()) "$expanded\n\n$tags" else expanded
            } else {
                errorMsg = "未能自动抓取推文全文，可直接发送原链接或点击重试"
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (!sending) onCancel() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "发送到 Memos",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (hasXLink) {
                        TextButton(
                            enabled = !expanding && !sending,
                            onClick = {
                                expanding = true
                                errorMsg = null
                                scope.launch {
                                    val expanded = onExpandX(content)
                                    expanding = false
                                    if (expanded != null) {
                                        val tags = defaultTags.trim()
                                        content = if (tags.isNotEmpty()) "$expanded\n\n$tags" else expanded
                                    } else {
                                        errorMsg = "未能抓取推文全文，可直接发送原链接"
                                    }
                                }
                            }
                        ) {
                            Text(if (expanding) "抓取中..." else "抓取推文全文")
                        }
                    }
                }

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )

                errorMsg?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(enabled = !sending, onClick = onCancel) {
                        Text("取消")
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        enabled = !sending && content.isNotBlank(),
                        onClick = {
                            sending = true
                            errorMsg = null
                            scope.launch {
                                val msg = onSend(content.trim())
                                sending = false
                                errorMsg = msg
                            }
                        }
                    ) {
                        if (sending) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = Color.White,
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(16.dp)
                            )
                        }
                        Text(if (sending) "发送中..." else "发送")
                    }
                }
            }
        }
    }
}
