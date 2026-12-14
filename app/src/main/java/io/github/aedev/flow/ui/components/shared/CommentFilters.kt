package io.github.aedev.flow.ui.components.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aedev.flow.R
import io.github.aedev.flow.data.local.CommentFilterPreferences
import io.github.aedev.flow.data.model.Comment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the comments list is currently asked to hide or find. */
data class CommentFilterRules(
    val query: String = "",
    val hideSponsored: Boolean = false,
    val blockedKeys: Set<String> = emptySet(),
) {
    val isActive: Boolean get() = query.isNotBlank() || hideSponsored || blockedKeys.isNotEmpty()
}

/** The key a comment's author is blocked by: the channel id, or the display name when there is none. */
fun Comment.authorBlockKey(): String = authorChannelId.ifBlank { "name:$author" }

private val SponsoredPatterns: List<Regex> =
    listOf(
        // Sponsorship and paid promotion wording.
        "\\bsponsor(ed|ing|ship|s)?\\b",
        "(^|\\W)#ad(\\W|$)",
        "\\bpaid (promotion|partnership|ad)\\b",
        "\\b(promo|coupon|discount|referral|affiliate) ?(code|link)\\b",
        "\\buse (my )?code\\b",
        "\\bgiveaway\\b",
        // Off-platform pitches that are almost always promotion or scams.
        "\\b(t\\.me|wa\\.me|bit\\.ly|tinyurl\\.com)/",
        "\\b(whatsapp|telegram)\\b.{0,40}\\d{6,}",
        "\\b(dm|message|text) me\\b.{0,40}\\b(invest|profit|crypto|trading|earn)",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

/**
 * A heuristic, not a promise: text that reads as a sponsorship, a promo code or an off-platform pitch.
 * It runs on the comment's own text and never leaves the device.
 */
fun isSponsoredComment(comment: Comment): Boolean {
    val text = comment.text
    if (text.isBlank()) return false
    return SponsoredPatterns.any { it.containsMatchIn(text) }
}

private fun Comment.matches(query: String): Boolean =
    text.contains(query, ignoreCase = true) || author.contains(query, ignoreCase = true)

private fun Comment.keep(rules: CommentFilterRules): Boolean =
    authorBlockKey() !in rules.blockedKeys && !(rules.hideSponsored && isSponsoredComment(this))

/** Blocked and sponsored comments are dropped from the list and from the replies under it; a search keeps a comment when it or a reply matches. */
fun applyCommentFilters(
    comments: List<Comment>,
    rules: CommentFilterRules,
): List<Comment> {
    if (!rules.isActive) return comments
    val query = rules.query.trim()
    return comments.mapNotNull { comment ->
        if (!comment.keep(rules)) return@mapNotNull null
        val replies = if (comment.replies.isEmpty()) comment.replies else comment.replies.filter { it.keep(rules) }
        if (query.isNotEmpty() && !comment.matches(query) && replies.none { it.matches(query) }) return@mapNotNull null
        if (replies.size == comment.replies.size) comment else comment.copy(replies = replies)
    }
}

/** The saved comment filters of this profile, with the setters the comments list needs. */
class CommentFilters(
    private val preferences: CommentFilterPreferences,
    private val scope: CoroutineScope,
    val hideSponsored: Boolean,
    val blocked: Map<String, String>,
) {
    fun setHideSponsored(hide: Boolean) {
        scope.launch { preferences.setHideSponsored(hide) }
    }

    fun block(comment: Comment) {
        scope.launch { preferences.blockAuthor(comment.authorBlockKey(), comment.author) }
    }

    fun unblock(key: String) {
        scope.launch { preferences.unblockAuthor(key) }
    }
}

@Composable
fun rememberCommentFilters(): CommentFilters {
    val context = LocalContext.current
    val preferences = remember(context) { CommentFilterPreferences(context) }
    val scope = rememberCoroutineScope()
    val hide by preferences.hideSponsored.collectAsStateWithLifecycle(initialValue = false)
    val blocked by preferences.blockedAuthors.collectAsStateWithLifecycle(initialValue = emptyMap())
    return remember(preferences, scope, hide, blocked) { CommentFilters(preferences, scope, hide, blocked) }
}

/** The search field above the comments, with a menu for hiding sponsored comments and for the blocked channels. */
@Composable
fun CommentFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    filters: CommentFilters,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var blockedOpen by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            placeholder = { Text(stringResource(R.string.comments_search_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear))
                    }
                }
            },
            shape = CircleShape,
            colors =
                TextFieldDefaults.colors(
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { menuOpen = true }) {
            Icon(
                Icons.Rounded.FilterList,
                contentDescription = stringResource(R.string.comments_filters),
                tint =
                    if (filters.hideSponsored || filters.blocked.isNotEmpty()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.comments_hide_sponsored)) },
                    leadingIcon = { Checkbox(checked = filters.hideSponsored, onCheckedChange = null) },
                    onClick = { filters.setHideSponsored(!filters.hideSponsored) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.comments_blocked_channels, filters.blocked.size)) },
                    onClick = {
                        menuOpen = false
                        blockedOpen = true
                    },
                )
            }
        }
    }
    if (blockedOpen) {
        BlockedCommentChannelsDialog(filters = filters, onDismiss = { blockedOpen = false })
    }
}

@Composable
private fun BlockedCommentChannelsDialog(
    filters: CommentFilters,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.comments_blocked_title)) },
        text = {
            if (filters.blocked.isEmpty()) {
                Text(
                    stringResource(R.string.comments_blocked_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                androidx.compose.foundation.layout.Column {
                    filters.blocked.forEach { (key, name) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(name, modifier = Modifier.weight(1f), maxLines = 1)
                            TextButton(onClick = { filters.unblock(key) }) {
                                Text(stringResource(R.string.comments_unblock))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
