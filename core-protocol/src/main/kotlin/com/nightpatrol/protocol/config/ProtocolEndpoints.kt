package com.nightpatrol.protocol.config

data class ProtocolEndpoints(
    val casBaseUrl: String = "https://ids.sdxiehe.edu.cn",
    val casLoginUrl: String = "https://ids.sdxiehe.edu.cn/authserver/login",
    val checkNeedCaptchaUrl: String = "https://ids.sdxiehe.edu.cn/authserver/checkNeedCaptcha.htl",
    val toSliderCaptchaUrl: String = "https://ids.sdxiehe.edu.cn/authserver/common/toSliderCaptcha.htl",
    val openSliderCaptchaUrl: String = "https://ids.sdxiehe.edu.cn/authserver/common/openSliderCaptcha.htl",
    val verifySliderCaptchaUrl: String = "https://ids.sdxiehe.edu.cn/authserver/common/verifySliderCaptcha.htl",
    val serviceUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swmzncqapp/*default/index.do",
    val getUserRolesUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swpubapp/NewMobileAPIController/getUserRoles.do",
    val setAppRoleUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swpubapp/NewMobileAPIController/setAppRole.do",
    val getKqInfoUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swmzncqapp/kqController/getKqInfo.do",
    val addKqInfoUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swmzncqapp/kqController/addKqInfo.do",
    val refererUrl: String = "https://xg.sdxiehe.edu.cn/xsfw/sys/swmzncqapp/*default/index.do",
    val userAgent: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
)
