package com.lostf1sh.pixelplayeross.data.model

enum class YourMixSource(val storageKey: String) {
    LIKED_AND_LOCAL("liked_and_local"),
    LIKED_ONLY("liked_only"),
    LOCAL_ONLY("local_only");

    companion object {
        fun fromStorageKey(key: String?): YourMixSource =
            entries.firstOrNull { it.storageKey == key } ?: LIKED_AND_LOCAL
    }
}
