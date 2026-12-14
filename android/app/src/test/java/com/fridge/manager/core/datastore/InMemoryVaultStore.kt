package com.fridge.manager.core.datastore

/** Phase 64 테스트용 메모리 저장소 */
class InMemoryVaultStore : VaultStore {
    val values = mutableMapOf<String, String>()

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}
