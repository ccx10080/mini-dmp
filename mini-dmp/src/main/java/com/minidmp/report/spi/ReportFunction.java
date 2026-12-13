package com.minidmp.report.spi;

import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;

import java.util.List;

/**
 * SPI 2：公式函数扩展点（Spring Bean 自动注册至 FunctionRegistry）。
 */
public interface ReportFunction {

    String name();

    String description();

    Object eval(List<Object> args, ReportExecContext ctx);
}
