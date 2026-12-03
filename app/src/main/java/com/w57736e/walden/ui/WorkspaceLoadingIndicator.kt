package com.w57736e.walden.ui

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WorkspaceLoadingIndicator(modifier: Modifier = Modifier) {
    LoadingIndicator(modifier)
}
