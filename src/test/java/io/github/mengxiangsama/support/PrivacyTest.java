package io.github.mengxiangsama.support;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;

class PrivacyTest {
    @ParameterizedTest
    @ValueSource(strings = {"电话 [号码] 邮箱 [邮箱]", "我的电子邮箱为 [邮箱]；手机号：[号码]",
            "收件[地址]，[私密信息]", "[私密信息]，联系方式：[号码]"})
    void stripsOnlyWholePrivateClauses(String text) {
        assertThat(Privacy.requestText(text)).isEmpty();
        assertThat(Privacy.requestText(text + "，那第八天呢？")).isEqualTo("那第八天呢？");
    }

    @ParameterizedTest
    @ValueSource(strings = {"订单号[号码]", "手机号怎么改？", "更换邮箱[邮箱]", "商品编号[号码]", "改收件[地址]"})
    void keepsTheBusinessPurposeOfAnIdentifier(String text) {
        assertThat(Privacy.requestText(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"短信验证码是 98 76 54", "校验码：９８７　６５４", "动态码为 98-76-54",
            "验证码 9876 54", "验证码 98\u200b76\u200b54", "OTP: 987 654", "987 654 是我的验证码",
            "验证码：9 8 7 6", "动态口令 98 76 54", "验证码：987654", "验证码 A98765", "验证码 9876AB",
            "OTP987654", "otp 987 654", "验证码 9876-AB", "手机验证码 ９８７－６５４"})
    void masksTheWholeLabeledCode(String input) {
        assertThat(Privacy.mask(input)).isEqualTo("[私密信息]");
        assertThat(Privacy.customerMessage(input + "，怎么退款？")).isEqualTo("[私密信息]，怎么退款？");
    }

    @ParameterizedTest
    @ValueSource(strings = {"验证码多久有效？", "退款等了 4 个工作日", "DEMO-1002 退款进度",
            "鞋子从42码换成41码", "第八天还能退吗？", "验证码有效期是 5 分钟", "订单金额 1234 元", "hotpot1234"})
    void unrelatedNumbersAreNotCodes(String input) {
        assertThat(Privacy.customerMessage(input)).isEqualTo(input);
    }
}
