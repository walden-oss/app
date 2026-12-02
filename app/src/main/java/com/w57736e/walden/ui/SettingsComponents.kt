package com.w57736e.walden.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun MetadataBadge(text: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun SettingsField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable () -> Unit,
    supportingText: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val colors = MaterialTheme.colorScheme
    TextField(value, onValueChange, modifier, label = label, supportingText = supportingText,
        leadingIcon = leadingIcon, isError = isError, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, minLines = minLines, maxLines = maxLines,
        shape = MaterialTheme.shapes.large,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.secondaryContainer,
            focusedTextColor = colors.onSecondaryContainer,
            focusedLabelColor = colors.onSecondaryContainer,
            focusedLeadingIconColor = colors.onSecondaryContainer,
            unfocusedContainerColor = colors.surfaceContainerHighest,
            errorContainerColor = colors.errorContainer,
            errorTextColor = colors.onErrorContainer,
            errorLabelColor = colors.onErrorContainer,
            errorLeadingIconColor = colors.onErrorContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ))
}


@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpandableSettings(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(visible,
        enter = expandVertically(motion.fastSpatialSpec(), expandFrom = androidx.compose.ui.Alignment.Top) +
            fadeIn(motion.fastEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec(), shrinkTowards = androidx.compose.ui.Alignment.Top) +
            fadeOut(motion.fastEffectsSpec())) {
        Column(content = content)
    }
}
