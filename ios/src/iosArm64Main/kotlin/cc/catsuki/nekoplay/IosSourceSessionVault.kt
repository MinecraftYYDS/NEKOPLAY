package cc.catsuki.nekoplay

import kotlinx.cinterop.*
import platform.CoreFoundation.*
import platform.Security.*

internal object IosSourceSessionVault : SourceSessionVault {
    private fun <T> query(key: String, block: MemScope.(List<Pair<CFStringRef?, CFTypeRef?>>) -> T): T = memScoped {
        val account = CFStringCreateWithCString(null, key, kCFStringEncodingUTF8)!!
        val service = CFStringCreateWithCString(null, "cc.catsuki.nekoplay.source-session", kCFStringEncodingUTF8)!!
        try {
            val fields = listOf(kSecClass to kSecClassGenericPassword, kSecAttrAccount to account, kSecAttrService to service)
            block(fields)
        } finally {
            CFRelease(account)
            CFRelease(service)
        }
    }

    private fun <T> dictionary(fields: List<Pair<CFStringRef?, CFTypeRef?>>, block: (CFDictionaryRef) -> T): T {
        val dict = CFDictionaryCreateMutable(null, fields.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        return try {
            for ((key, value) in fields) CFDictionaryAddValue(dict, key, value)
            block(dict)
        } finally { CFRelease(dict) }
    }

    override fun read(key: String): String? = query(key) { fields ->
        val result = alloc<CFTypeRefVar>()
        val code = dictionary(fields + (kSecReturnData to kCFBooleanTrue)) { SecItemCopyMatching(it, result.ptr) }
        if (code == errSecItemNotFound) return@query null
        check(code == errSecSuccess)
        val data: CFDataRef = checkNotNull(result.value).reinterpret()
        try {
            CFDataGetBytePtr(data)?.readBytes(CFDataGetLength(data).toInt())?.decodeToString()
        } finally { CFRelease(data) }
    }

    override fun write(key: String, value: String?) = query(key) { fields ->
        if (value == null) {
            val code = dictionary(fields, ::SecItemDelete)
            check(code == errSecSuccess || code == errSecItemNotFound)
        } else {
            val bytes = value.encodeToByteArray()
            val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.toLong()) }!!
            try {
                val attrs = listOf(kSecValueData to data, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                val code = dictionary(fields) { match -> dictionary(attrs) { SecItemUpdate(match, it) } }
                if (code == errSecItemNotFound) check(dictionary(fields + attrs) { SecItemAdd(it, null) } == errSecSuccess)
                else check(code == errSecSuccess)
            } finally { CFRelease(data) }
        }
    }
}
