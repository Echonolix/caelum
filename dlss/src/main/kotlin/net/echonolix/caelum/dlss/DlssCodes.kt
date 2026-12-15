package net.echonolix.caelum.dlss

/** Known result values in NGX API 1.5. Preserve the original UInt for newer drivers. */
public enum class DlssNgxCode(public val value: UInt) {
    SUCCESS(1u),
    FAIL(0xbad00000u),
    FEATURE_NOT_SUPPORTED(0xbad00001u),
    PLATFORM_ERROR(0xbad00002u),
    FEATURE_ALREADY_EXISTS(0xbad00003u),
    FEATURE_NOT_FOUND(0xbad00004u),
    INVALID_PARAMETER(0xbad00005u),
    SCRATCH_BUFFER_TOO_SMALL(0xbad00006u),
    NOT_INITIALIZED(0xbad00007u),
    UNSUPPORTED_INPUT_FORMAT(0xbad00008u),
    RW_FLAG_MISSING(0xbad00009u),
    MISSING_INPUT(0xbad0000au),
    UNABLE_TO_INITIALIZE_FEATURE(0xbad0000bu),
    OUT_OF_DATE(0xbad0000cu),
    OUT_OF_GPU_MEMORY(0xbad0000du),
    UNSUPPORTED_FORMAT(0xbad0000eu),
    UNABLE_TO_WRITE_TO_APP_DATA_PATH(0xbad0000fu),
    UNSUPPORTED_PARAMETER(0xbad00010u),
    DENIED(0xbad00011u),
    NOT_IMPLEMENTED(0xbad00012u),
    ;

    public companion object {
        public fun fromRaw(result: UInt): DlssNgxCode? = entries.firstOrNull { it.value == result }
    }
}

/** High word of the Caelum bridge result. The low word carries NGX's own result. */
public enum class DlssBridgeError(public val value: Int) {
    OK(0), BAD_ARGUMENT(1), WRONG_OWNER(2), IN_USE(3), BAD_OUTPUT(4), EXCEPTION(5), CAPACITY(6),
}

/** Bitmask in [DlssRequirements.supportFlags]. A zero mask indicates support. */
public object DlssSupport {
    public const val SUPPORTED: UInt = 0u
    public const val CHECK_NOT_PRESENT: UInt = 1u
    public const val DRIVER_VERSION_UNSUPPORTED: UInt = 2u
    public const val ADAPTER_UNSUPPORTED: UInt = 4u
    public const val OS_VERSION_BELOW_MINIMUM_SUPPORTED: UInt = 8u
    public const val NOT_IMPLEMENTED: UInt = 16u
}
