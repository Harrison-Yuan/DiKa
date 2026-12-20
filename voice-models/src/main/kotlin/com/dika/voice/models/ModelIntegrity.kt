package com.dika.voice.models

/** 模型完整性校验结果：与已知良好哈希比对。 */
enum class ModelIntegrity {
    /** 所有文件存在且哈希一致。 */
    INTACT,
    /** 文件缺失、为空或哈希不一致。 */
    CORRUPT,
    /** 文件存在，但至少有一个文件没有可比较的哈希记录。 */
    UNVERIFIED,
}
