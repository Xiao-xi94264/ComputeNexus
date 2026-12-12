package com.computenexus.service;

import com.computenexus.domain.ReferenceQuote;

/**
 * 一次成功采集的结果：登记得到的参考报价与保存的采集记录编号。
 *
 * @param collectionRunId 本次保存的成功采集记录编号
 * @param quote           本次采集登记的参考报价（原样重复采集时为既有报价）
 */
public record QuoteCollectionOutcome(long collectionRunId, ReferenceQuote quote) {
}
