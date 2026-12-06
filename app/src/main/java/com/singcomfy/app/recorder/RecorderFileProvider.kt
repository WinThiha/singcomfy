package com.singcomfy.app.recorder

import androidx.core.content.FileProvider

/** Dedicated FileProvider subclass so it never collides with the github flavor's update FileProvider. */
class RecorderFileProvider : FileProvider()
