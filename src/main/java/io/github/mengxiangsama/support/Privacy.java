package io.github.mengxiangsama.support;

import java.util.regex.Matcher;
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

    private static final Pattern AFTER_SALES = Pattern.compile(
            "(?:请问|那|我想问)?(?:怎么(?:申请)?退款|如何(?:申请)?退款|退货(?:运费|邮费)(?:谁承担|谁出|谁付)"
            + "|(?:鞋子?|商品)?(?:不合脚|不合适|尺码不合适)?怎么退货?"
            + "|(?:银行卡|余额|微信支付|支付宝)?退款(?:多久|几天|什么时候)能?到账"
            + "|怎么改(?:收货)?地址|(?:为什么|怎么)还?没发货|(?:物流|快递)怎么还?没更新)");

    private Privacy() {}

    // An address can span several comma-separated fragments. Do not unmask
    // everything after the first comma, even when a later clause is a request.
    private static String maskAddress(String span) {
        StringBuilder result = new StringBuilder("[地址]");
        String[] parts = span.split("[，,；;]+");
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].replaceAll("\\h+", "");
            String safe = AFTER_SALES.matcher(part).matches() ? part : HandoffIntent.safeClause(part);
            if (!safe.isEmpty()) {
                result.append('，').append(safe);
            }
        }
        return Matcher.quoteReplacement(result.toString());
    }

    static String mask(String value) {
        return mask(value, false);
    }

    static String customerMessage(String value) {
        return mask(value, true);
    }

    private static String mask(String value, boolean keepRequests) {
        StringBuilder normalized = new StringBuilder();
        value.strip().codePoints().forEach(c -> normalized.appendCodePoint(
                c >= '０' && c <= '９' ? c - '０' + '0' : c));
        String text = normalized.toString();
        text = SECRET.matcher(text).replaceAll("[私密信息]");
        text = EMAIL.matcher(text).replaceAll("[邮箱]");
        text = ORDER.matcher(text).replaceAll("[订单号]");
        text = NUMBER.matcher(text).replaceAll("[号码]");
        var addresses = ADDRESS.matcher(text);
        return keepRequests ? addresses.replaceAll(match -> maskAddress(match.group())) : addresses.replaceAll("[地址]");
    }
}
