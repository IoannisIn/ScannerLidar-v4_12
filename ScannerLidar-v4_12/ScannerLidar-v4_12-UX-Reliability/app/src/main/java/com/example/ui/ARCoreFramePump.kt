package com.example.ui

import android.app.Activity
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Build
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.example.arcore.ARCorePoseManager
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Tiny invisible-in-practice GLSurfaceView used only to provide ARCore with a valid OpenGL
 * context and continuously call Session.update(). The LiDAR point cloud remains rendered by
 * the existing Compose Canvas viewport; this surface does not render the camera preview.
 */
@Composable
fun ARCoreFramePump(
    poseManager: ARCorePoseManager,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val glView = remember(poseManager) {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true

            setRenderer(object : GLSurfaceView.Renderer {
                private var cameraTextureId: Int = -1

                override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                    val textures = IntArray(1)
                    GLES20.glGenTextures(1, textures, 0)
                    cameraTextureId = textures[0]

                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                        GLES20.GL_TEXTURE_MIN_FILTER,
                        GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                        GLES20.GL_TEXTURE_MAG_FILTER,
                        GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                        GLES20.GL_TEXTURE_WRAP_S,
                        GLES20.GL_CLAMP_TO_EDGE
                    )
                    GLES20.glTexParameteri(
                        GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                        GLES20.GL_TEXTURE_WRAP_T,
                        GLES20.GL_CLAMP_TO_EDGE
                    )
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

                    GLES20.glClearColor(0f, 0f, 0f, 1f)
                }

                override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                    GLES20.glViewport(0, 0, width, height)

                    val activity = context as? Activity
                    val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        activity?.display?.rotation ?: Surface.ROTATION_0
                    } else {
                        @Suppress("DEPRECATION")
                        activity?.windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
                    }

                    poseManager.onGlSurfaceChanged(rotation, width, height)
                }

                override fun onDrawFrame(gl: GL10?) {
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    if (cameraTextureId > 0) {
                        poseManager.onGlFrame(cameraTextureId)
                    }
                }
            })

            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    DisposableEffect(glView, active) {
        if (active) glView.onResume() else glView.onPause()
        onDispose { glView.onPause() }
    }

    AndroidView(
        factory = { glView },
        modifier = modifier
    )
}
