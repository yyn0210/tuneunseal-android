package com.janeluo.tuneunseal.store

import java.io.File

/**
 * Injectable storage roots for [JsonStore].
 *
 * Mirrors desktop `Store::new(data_dir, cache_dir)` but never reads
 * environment variables (Android has no `TUNEUNSEAL_DATA_DIR`; see
 * `docs/parity-differences.md` SY-07). Production code passes the app's
 * private directories (`context.filesDir` as [dataDir], `context.cacheDir` as
 * [cacheDir]); tests pass temporary directories for isolation.
 */
data class StoreRoots(
    val dataDir: File,
    val cacheDir: File,
) {
    companion object {
        /** App-private layout: `filesDir` for data, `cacheDir` for caches. */
        fun appPrivate(filesDir: File, cacheDir: File): StoreRoots = StoreRoots(filesDir, cacheDir)
    }
}
