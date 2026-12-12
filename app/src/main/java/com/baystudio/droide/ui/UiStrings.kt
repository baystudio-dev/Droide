package com.baystudio.droide.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource

/** Localized template text; arguments render exactly like a Kotlin string template, including null. */
@Composable
@ReadOnlyComposable
internal fun uiString(@StringRes id: Int, vararg args: Any?): String =
    stringResource(id, *Array<Any>(args.size) { args[it].toString() })
