package com.w57736e.walden.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.w57736e.walden.R
import com.w57736e.walden.model.validGuestUsername
import com.w57736e.walden.tr

@Composable
internal fun GuestUsernameField(value: String, update: (String) -> Unit, hint: String? = null,
    submit: (() -> Unit)? = null, existingAccount: Boolean = false) {
    val error = !existingAccount && value.isNotEmpty() && !validGuestUsername(value)
    val support = if (error) tr(if (value == "root") R.string.guest_username_reserved else R.string.guest_username_invalid)
        else hint
    SettingsField(
        value, update, Modifier.fillMaxWidth(),
        label = { Text(tr(R.string.text_linux_username)) },
        leadingIcon = { Icon(Icons.Default.Person, null) },
        supportingText = support?.let { { Text(it) } },
        isError = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false,
            imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = submit?.let { { it() } }),
    )
}

@Composable
internal fun GuestUsernameDialog(current: String, close: () -> Unit, save: (String) -> Unit) {
    var username by rememberSaveable(current) { mutableStateOf(current) }
    val valid = username.isEmpty() || validGuestUsername(username)
    val submit = { if (valid) { save(username); close() } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.guest_user_session)) },
        text = { GuestUsernameField(username, { username = it }, tr(R.string.guest_username_settings_hint), submit) },
        confirmButton = { Button(onClick = submit, enabled = valid) { Text(tr(R.string.text_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}
