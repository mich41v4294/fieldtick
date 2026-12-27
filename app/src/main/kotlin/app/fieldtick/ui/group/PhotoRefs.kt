package app.fieldtick.ui.group

import app.fieldtick.group.PhotoBlob

/** Reads the optional full-photo part of a [PhotoBlob] (GROUP_MODE.md 14.2). */
object PhotoRefs {
    fun fullId(p: PhotoBlob): String? = p.fullBlobId
    fun fullBytes(p: PhotoBlob): Long = p.fullSize.toLong()
}
