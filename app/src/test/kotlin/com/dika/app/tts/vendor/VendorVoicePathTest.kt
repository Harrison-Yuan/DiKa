package com.dika.app.tts.vendor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The document-id half of the voice-pack import fallback. A head unit whose picker denies the stream
 * is only recoverable when the URI still names a readable path, so every URI shape a DiLink file
 * picker is known to return has to map exactly (RAGJ76, 2026-12-23: "导入失败报错permission denial").
 */
class VendorVoicePathTest {

    @Test fun `an internal-storage document resolves under the emulated volume`() {
        assertEquals(
            "/storage/emulated/0/Download/MultiTTS语音包小团团.zip",
            externalDocumentFile("primary:Download/MultiTTS语音包小团团.zip")?.path,
        )
    }

    @Test fun `a nested folder keeps every segment of the document path`() {
        assertEquals(
            "/storage/emulated/0/voice packs/xiaotuantuan.zip",
            externalDocumentFile("primary:voice packs/xiaotuantuan.zip")?.path,
        )
    }

    @Test fun `a removable volume id names its own storage directory`() {
        assertEquals(
            "/storage/8EF0-1D05/MultiTTS语音包小团团.zip",
            externalDocumentFile("8EF0-1D05:MultiTTS语音包小团团.zip")?.path,
        )
        assertEquals(
            "/storage/1234-5678/Download/pack.zip",
            externalDocumentFile("1234-5678:Download/pack.zip")?.path,
        )
    }

    @Test fun `a document id without a path is not a file`() {
        assertNull(externalDocumentFile("8EF0-1D05:"))
        assertNull(externalDocumentFile("primary:"))
    }

    @Test fun `another authority's document id resolves to nothing rather than a guess`() {
        assertNull(externalDocumentFile("com.android.providers.downloads.documents:raw:123"))
        assertNull(externalDocumentFile("image:42"))
        assertNull(externalDocumentFile("ZZZZ-9999:pack.zip"))
        assertNull(externalDocumentFile(null))
    }
}
