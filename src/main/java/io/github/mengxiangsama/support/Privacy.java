package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

/** Best-effort masking for common Chinese support messages, before persistence and inference. */
final class Privacy {
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:验证码|密码|口令|支付密码|api[ _-]?key|token)[\\s是为:：=]*[\\w./+\\-=]{4,}");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+'-]+@[\\w.-]+\\.[a-zA-Z]{2,}");
    private static final Pattern ORDER = Pattern.compile(
            "(?i)(?:订单(?:号|编号)?|运单号|快递单号|单号|交易号)[\\s是为:：#=]*(?!DEMO-\\d{4}(?![a-z0-9]))(?=[a-z\\d-]*\\d)[a-z\\d-]{6,}");
    private static final Pattern NUMBER = Pattern.compile("(?<!\\d)(?:\\+?\\d[ \\t-]?){7,}[\\dXx]");
    private static final Pattern ADDRESS = Pattern.compile(
            "(?:地址(?:是|为|[:：])|(?:寄|送|改|发)到(?=.{0,38}(?:路|号|市|镇|街|县|楼))|"
            + "[\\p{IsHan}]{2,8}(?:省|市|区|县|镇|街道|路|小区|大厦)(?=.{0,35}(?:号|栋|室|单元|路|街道|区|县|楼)))"
            + "[^。？！?!\\r\\n]{1,180}");

    private Privacy() {}

    static String mask(String value) {
        StringBuilder normalized = new StringBuilder();
        value.strip().codePoints().forEach(c -> normalized.appendCodePoint(
                c >= '０' && c <= '９' ? c - '０' + '0' : c));
        String text = normalized.toString();
        text = SECRET.matcher(text).replaceAll("[私密信息]");
        text = EMAIL.matcher(text).replaceAll("[邮箱]");
        text = ORDER.matcher(text).replaceAll("[订单号]");
        text = NUMBER.matcher(text).replaceAll("[号码]");
        return ADDRESS.matcher(text).replaceAll("[地址]");
    }
}
