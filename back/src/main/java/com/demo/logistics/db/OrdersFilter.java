package com.demo.logistics.db;

import java.util.ArrayList;
import java.util.List;

/** 订单查询条件：前端过滤、Agent 工具、测试断言共用同一套语义。 */
public class OrdersFilter {

    public String orderNo;
    public String customerName;
    public String country;
    public String region;
    public String status;
    public List<String> statusIn;
    public String goods;
    public String keyword;

    public static OrdersFilter of() { return new OrdersFilter(); }

    public OrdersFilter orderNo(String v) { this.orderNo = v; return this; }
    public OrdersFilter customer(String v) { this.customerName = v; return this; }
    public OrdersFilter country(String v) { this.country = v; return this; }
    public OrdersFilter region(String v) { this.region = v; return this; }
    public OrdersFilter status(String v) { this.status = v; return this; }
    public OrdersFilter statusIn(List<String> v) { this.statusIn = v; return this; }
    public OrdersFilter goods(String v) { this.goods = v; return this; }
    public OrdersFilter keyword(String v) { this.keyword = v; return this; }

    public List<Object> args() {
        List<Object> a = new ArrayList<>();
        if (orderNo != null && !orderNo.isBlank()) { a.add(orderNo); }
        if (customerName != null && !customerName.isBlank()) { a.add(customerName); }
        if (country != null && !country.isBlank()) { a.add(country); }
        if (region != null && !region.isBlank()) { a.add(region); }
        if (status != null && !status.isBlank()) { a.add(status); }
        if (statusIn != null && !statusIn.isEmpty()) { a.addAll(statusIn); }
        if (goods != null && !goods.isBlank()) { a.add("%" + goods + "%"); }
        if (keyword != null && !keyword.isBlank()) {
            a.add("%" + keyword + "%");
            a.add("%" + keyword + "%");
        }
        return a;
    }

    public String whereClause() {
        StringBuilder sb = new StringBuilder(" where 1=1");
        if (orderNo != null && !orderNo.isBlank()) sb.append(" and order_no = ?");
        if (customerName != null && !customerName.isBlank()) sb.append(" and customer_name = ?");
        if (country != null && !country.isBlank()) sb.append(" and country = ?");
        if (region != null && !region.isBlank()) sb.append(" and region = ?");
        if (status != null && !status.isBlank()) sb.append(" and ship_status = ?");
        if (statusIn != null && !statusIn.isEmpty()) {
            sb.append(" and ship_status in (");
            for (int i = 0; i < statusIn.size(); i++) sb.append(i == 0 ? "?" : ",?");
            sb.append(")");
        }
        if (goods != null && !goods.isBlank()) sb.append(" and goods_name like ?");
        if (keyword != null && !keyword.isBlank()) {
            sb.append(" and (order_no like ? or customer_name like ?)");
        }
        return sb.toString();
    }

    public String describe() {
        List<String> parts = new ArrayList<>();
        if (customerName != null) parts.add("客户=" + customerName);
        if (country != null) parts.add("国家=" + country);
        if (region != null) parts.add("区域=" + region);
        if (status != null) parts.add("状态=" + status);
        if (statusIn != null) parts.add("状态∈" + statusIn);
        if (goods != null) parts.add("货物=" + goods);
        if (orderNo != null) parts.add("单号=" + orderNo);
        if (keyword != null) parts.add("关键词=" + keyword);
        return parts.isEmpty() ? "全部订单" : String.join("，", parts);
    }
}
