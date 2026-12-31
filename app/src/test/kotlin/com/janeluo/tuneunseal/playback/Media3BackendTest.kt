package com.janeluo.tuneunseal.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.FileNotFoundException

class Media3BackendTest {

    @Test
    fun io_codes_map_to_missing_source_and_permission_denied() {
        assertEquals(
            PlaybackError.MISSING_SOURCE,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, null),
        )
        assertEquals(
            PlaybackError.PERMISSION_DENIED,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, null),
        )
    }

    @Test
    fun io_unspecified_uses_cause_chain_fallback_and_fails_to_load_failed() {
        assertEquals(
            PlaybackError.LOAD_FAILED,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, null),
        )
        assertEquals(
            PlaybackError.MISSING_SOURCE,
            mapMedia3Error(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                FileNotFoundException("SAF document no longer exists"),
            ),
        )
        assertEquals(
            PlaybackError.PERMISSION_DENIED,
            mapMedia3Error(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                IllegalStateException("wrapped", SecurityException("grant revoked")),
            ),
        )
    }

    @Test
    fun wrapped_saf_file_not_found_message_maps_to_missing_source() {
        // API 34 DocumentsProvider throws IllegalArgumentException whose
        // message contains the FileNotFoundException text but no cause object.
        val wrapped = IllegalArgumentException(
            "Failed to determine if primary:Music/TuneTest/sample.mp3 is child of " +
                "primary:Music/TuneTest: java.io.FileNotFoundException: Missing file for " +
                "primary:Music/TuneTest/sample.mp3 at /storage/emulated/0/Music/TuneTest/sample.mp3",
        )
        val loader = RuntimeException("Unexpected IllegalArgumentException: " + wrapped.message, wrapped)
        assertEquals(
            PlaybackError.MISSING_SOURCE,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, loader),
        )
        assertEquals(
            PlaybackError.MISSING_SOURCE,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED + 10_000, loader),
        )
        assertEquals(
            PlaybackError.PERMISSION_DENIED,
            mapMedia3Error(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                IllegalArgumentException("Permission Denial: opening provider requires grant"),
            ),
        )
    }

    @Test
    fun generic_error_code_still_uses_cause_fallback() {
        assertEquals(
            PlaybackError.MISSING_SOURCE,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED + 10_000, FileNotFoundException()),
        )
        assertEquals(
            PlaybackError.PERMISSION_DENIED,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED + 10_000, SecurityException()),
        )
        assertEquals(
            PlaybackError.PLAYBACK_FAILED,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED + 10_000, null),
        )
    }

    @Test
    fun network_and_format_codes_keep_existing_categories() {
        assertEquals(
            PlaybackError.LOAD_FAILED,
            mapMedia3Error(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null),
        )
        assertEquals(
            PlaybackError.UNSUPPORTED_FORMAT,
            mapMedia3Error(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null),
        )
        assertEquals(
            PlaybackError.PLAYBACK_FAILED,
            mapMedia3Error(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, null),
        )
    }

    @Test
    fun source_probe_main_thread_guard_throws_on_main_and_passes_off_main() {
        assertThrows(IllegalStateException::class.java) {
            checkNotMainThread(isMainThread = true, operation = "Media3Backend.sourceExists")
        }
        checkNotMainThread(isMainThread = false, operation = "Media3Backend.sourceExists")
    }
}
