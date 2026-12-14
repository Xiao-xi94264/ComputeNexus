package com.computenexus.common;

/** 人民币口径用于新增国内业务，历史记录读取原币种。 */
public final class DomesticCurrency {

    public static final String CNY = "CNY";

    private DomesticCurrency() {
    }

    public static String requireCny(String currency, ErrorCode errorCode) {
        if (currency == null || !CNY.equalsIgnoreCase(currency.trim())) {
            throw new BizException(errorCode, "新增国内业务仅支持人民币（CNY）");
        }
        return CNY;
    }
}
