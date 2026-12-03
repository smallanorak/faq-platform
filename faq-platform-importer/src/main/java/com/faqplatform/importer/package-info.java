/**
 * 导入导出模块（预留扩展点）。
 * <p>当前 CSV 导入导出已由 {@code faq-platform-faq} 的 {@code FaqImportExportService} 提供，
 * 因为它需要直接复用 FAQ 的写入、去重与状态规则（放这里会造成 faq ← importer 的循环依赖）。</p>
 * <p>本模块保留给需要独立依赖的场景：Excel（POI/EasyExcel）、第三方知识库同步、异步大批量导入，
 * 实现时以 {@code ImporterPlugin} SPI 接入，由 server 装配，不直接耦合业务 Service。</p>
 */
package com.faqplatform.importer;
