public final class StringDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.length() != 11) throw new IllegalArgumentException("手机号长度非法");
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    static String maskByBuilder(String phone) {
        if (phone == null || phone.length() != 11) throw new IllegalArgumentException("手机号长度非法");
        return new StringBuilder(11).append(phone, 0, 3).append("****").append(phone.substring(7)).toString();
    }

    public static void main(String[] args) {
        String a = "abc";
        String b = "ab" + "c";      // 编译期常量折叠
        String c = new String("abc");
        check(a == b, "常量池应复用");
        check(a != c, "new 应创建新对象");
        check(a.equals(c), "equals 比较内容");

        String joined = String.join(",", "a", "b", "c");
        check("a,b,c".equals(joined), "join 结果错误");
        check("a,b,".split(",").length == 2, "默认 split 应丢弃尾部空串");
        String[] parts = "a,b,".split(",", -1);
        check(parts.length == 3 && parts[2].isEmpty(), "limit=-1 应保留尾部空串");

        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 3; i++) builder.append(i).append(';');
        check("0;1;2;".equals(builder.toString()), "StringBuilder 拼接错误");

        check("138****5678".equals(maskPhone("13812345678")), "脱敏结果错误");
        check(maskPhone("13812345678").equals(maskByBuilder("13812345678")), "两种实现应一致");
        boolean rejected = false;
        try { maskPhone("123"); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "短号码应被拒绝");
        System.out.println("PASS StringDemo: immutability, equals vs ==, split limit, redaction");
    }
}