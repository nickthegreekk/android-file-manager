package com.nikosm.filemanager

import android.content.Intent
import androidx.compose.runtime.Composable

/** Release builds ship no development harnesses. */
@Composable
fun DevHarness(extras: Intent?): Boolean = false
