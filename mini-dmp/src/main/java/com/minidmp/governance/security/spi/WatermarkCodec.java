package com.minidmp.governance.security.spi;

import java.util.Optional;

/**
 * 数字水印编解码器 SPI（数据安全第 4 项）：
 * 支持在文本/导出数据中嵌入肉眼不可见的隐形追踪水印，并从疑似外泄片段中无损还原责任主体。
 */
public interface WatermarkCodec {

    String codecName();

    /** 将追踪载荷以隐形水印形式嵌入可见文本 */
    String embed(String visibleText, String payload);

    /** 从任意包含水印的文本片段中提取原始追踪载荷 */
    Optional<String> extract(String text);

    /** 移除文本中的隐形水印字符，还原纯净可见文本 */
    String strip(String text);
}
