package com.demo.logistics.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 业务词表：国家/区域/城市/货物/价格。规则 Planner 与前端提示共用。 */
public final class Catalog {

    public static final Map<String, String> COUNTRY_REGION = new LinkedHashMap<>();
    public static final Map<String, String> CITY_COUNTRY = new LinkedHashMap<>();
    public static final Map<String, Double> GOODS_PRICE = new LinkedHashMap<>();
    public static final Map<String, String> GOODS_CATEGORY = new LinkedHashMap<>();
    public static final Set<String> BANNED_GOODS = new LinkedHashSet<>();
    public static final Set<String> UNSUPPORTED_COUNTRIES = new LinkedHashSet<>();
    /** 食品接触类货物：入境前要先查目的国材质标准，提示并等用户确认后再建单。 */
    public static final Set<String> NOTICE_GOODS = new LinkedHashSet<>();
    /** 单票件数上限，超过转人工拆票。 */
    public static final int MAX_QTY_PER_ORDER = 200;

    public static final List<String> STATUSES = List.of(
            "待发货", "已发货", "运输中", "清关中", "派送中", "已签收", "已取消", "物流暂停");
    public static final List<String> ACTIVE_STATUSES = List.of(
            "待发货", "已发货", "运输中", "清关中", "派送中");

    static {
        COUNTRY_REGION.put("德国", "欧洲");
        COUNTRY_REGION.put("法国", "欧洲");
        COUNTRY_REGION.put("英国", "欧洲");
        COUNTRY_REGION.put("意大利", "欧洲");
        COUNTRY_REGION.put("西班牙", "欧洲");
        COUNTRY_REGION.put("荷兰", "欧洲");
        COUNTRY_REGION.put("波兰", "欧洲");
        COUNTRY_REGION.put("美国", "北美");
        COUNTRY_REGION.put("加拿大", "北美");
        COUNTRY_REGION.put("澳大利亚", "大洋洲");
        COUNTRY_REGION.put("日本", "日韩");
        COUNTRY_REGION.put("韩国", "日韩");
        COUNTRY_REGION.put("新加坡", "东南亚");
        COUNTRY_REGION.put("马来西亚", "东南亚");
        COUNTRY_REGION.put("巴西", "南美");

        CITY_COUNTRY.put("柏林", "德国");
        CITY_COUNTRY.put("慕尼黑", "德国");
        CITY_COUNTRY.put("汉堡", "德国");
        CITY_COUNTRY.put("法兰克福", "德国");
        CITY_COUNTRY.put("巴黎", "法国");
        CITY_COUNTRY.put("里昂", "法国");
        CITY_COUNTRY.put("伦敦", "英国");
        CITY_COUNTRY.put("曼彻斯特", "英国");
        CITY_COUNTRY.put("米兰", "意大利");
        CITY_COUNTRY.put("罗马", "意大利");
        CITY_COUNTRY.put("马德里", "西班牙");
        CITY_COUNTRY.put("巴塞罗那", "西班牙");
        CITY_COUNTRY.put("阿姆斯特丹", "荷兰");
        CITY_COUNTRY.put("鹿特丹", "荷兰");
        CITY_COUNTRY.put("华沙", "波兰");
        CITY_COUNTRY.put("纽约", "美国");
        CITY_COUNTRY.put("洛杉矶", "美国");
        CITY_COUNTRY.put("芝加哥", "美国");
        CITY_COUNTRY.put("多伦多", "加拿大");
        CITY_COUNTRY.put("悉尼", "澳大利亚");
        CITY_COUNTRY.put("墨尔本", "澳大利亚");
        CITY_COUNTRY.put("东京", "日本");
        CITY_COUNTRY.put("大阪", "日本");
        CITY_COUNTRY.put("首尔", "韩国");
        CITY_COUNTRY.put("新加坡", "新加坡");
        CITY_COUNTRY.put("吉隆坡", "马来西亚");
        CITY_COUNTRY.put("圣保罗", "巴西");

        GOODS_PRICE.put("蓝牙耳机", 18.5);
        GOODS_PRICE.put("手机壳", 2.2);
        GOODS_PRICE.put("数据线", 1.8);
        GOODS_PRICE.put("智能手表", 32.0);
        GOODS_PRICE.put("机械键盘", 29.9);
        GOODS_PRICE.put("运动水杯", 6.5);
        GOODS_PRICE.put("水杯", 5.5);
        GOODS_PRICE.put("电源适配器", 9.9);
        GOODS_PRICE.put("鼠标", 7.5);
        GOODS_PRICE.put("玩具车", 5.5);
        GOODS_PRICE.put("电动牙刷", 15.0);
        GOODS_PRICE.put("硅胶餐具", 3.0);
        GOODS_PRICE.put("眼镜架", 8.8);
        GOODS_PRICE.put("衣服", 12.0);
        GOODS_PRICE.put("鞋子", 22.0);
        GOODS_PRICE.put("陶瓷杯", 6.0);
        GOODS_PRICE.put("木质相框", 7.0);
        GOODS_PRICE.put("手机支架", 4.2);
        GOODS_PRICE.put("充电宝", 25.0);
        GOODS_PRICE.put("锂电池", 15.0);
        GOODS_PRICE.put("香水", 30.0);
        GOODS_PRICE.put("洗面奶", 8.0);
        GOODS_PRICE.put("面膜", 5.0);

        GOODS_CATEGORY.put("蓝牙耳机", "带电");
        GOODS_CATEGORY.put("智能手表", "带电");
        GOODS_CATEGORY.put("电动牙刷", "带电");
        GOODS_CATEGORY.put("充电宝", "带电");
        GOODS_CATEGORY.put("锂电池", "带电");
        GOODS_CATEGORY.put("香水", "液体");
        GOODS_CATEGORY.put("洗面奶", "液体");
        GOODS_CATEGORY.put("面膜", "液体");

        BANNED_GOODS.add("锂电池");
        BANNED_GOODS.add("香水");
        BANNED_GOODS.add("洗面奶");
        BANNED_GOODS.add("面膜");

        UNSUPPORTED_COUNTRIES.add("巴西");
        UNSUPPORTED_COUNTRIES.add("阿根廷");
        UNSUPPORTED_COUNTRIES.add("俄罗斯");
        UNSUPPORTED_COUNTRIES.add("印度");
        UNSUPPORTED_COUNTRIES.add("土耳其");

        NOTICE_GOODS.add("水杯");
        NOTICE_GOODS.add("运动水杯");
        NOTICE_GOODS.add("陶瓷杯");
        NOTICE_GOODS.add("硅胶餐具");
    }

    private Catalog() {
    }

    public static String category(String goods) {
        return GOODS_CATEGORY.getOrDefault(goods, "普货");
    }

    public static double price(String goods) {
        return GOODS_PRICE.getOrDefault(goods, 5.0);
    }

    public static String regionOf(String country) {
        return COUNTRY_REGION.getOrDefault(country, "其他");
    }

    public static List<String> countriesOfRegion(String region) {
        List<String> out = new ArrayList<>();
        COUNTRY_REGION.forEach((c, r) -> {
            if (r.equals(region)) out.add(c);
        });
        return out;
    }

    public static List<String> allCountries() {
        return new ArrayList<>(COUNTRY_REGION.keySet());
    }
}
