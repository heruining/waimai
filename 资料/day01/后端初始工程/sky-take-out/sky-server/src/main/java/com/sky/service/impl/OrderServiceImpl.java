package com.sky.service.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.sky.constant.MessageConstant;
import com.sky.constant.StatusConstant;
import com.sky.context.BaseContext;
import com.sky.dto.*;
import com.sky.entity.*;
import com.sky.exception.AddressBookBusinessException;
import com.sky.exception.OrderBusinessException;
import com.sky.exception.ShoppingCartBusinessException;
import com.sky.mapper.*;
import com.sky.result.PageResult;
import com.sky.service.OrderService;
import com.sky.utils.HttpClientUtil;
import com.sky.utils.WeChatPayUtil;
import com.sky.vo.OrderPaymentVO;
import com.sky.vo.OrderStatisticsVO;
import com.sky.vo.OrderSubmitVO;
import com.sky.vo.OrderVO;

import com.sky.websocket.WebSocketServer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.util.CollectionUtils;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 订单
 */
@Service
@Slf4j
public class OrderServiceImpl implements OrderService {
    private static final BigDecimal WECHAT_DEMO_AMOUNT = new BigDecimal("0.01");
    private static final Profiles SIMULATED_PAYMENT_PROFILE = Profiles.of("dev & !prod & !production");
    @Value("${sky.shop.address}")
    private String shopAddress;

    @Value("${sky.baidu.ak}")
    private String ak;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderDetailMapper orderDetailMapper;
    @Autowired
    private ShoppingCartMapper shoppingCartMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private AddressBookMapper addressBookMapper;
    @Autowired
    private WeChatPayUtil weChatPayUtil;

    @Autowired
    private Environment environment;

    @Autowired
    private DishMapper dishMapper;
    @Autowired
    private SetmealMapper  setmealMapper;
    @Autowired
    private WebSocketServer webSocketServer;

    /**
     * 检查客户的收货地址是否超出配送范围
     * @param address
     */
    private void checkOutOfRange(String address) {
        Map map = new HashMap();
        map.put("address",shopAddress);
        map.put("output","json");
        map.put("ak",ak);

        //获取店铺的经纬度坐标
        String shopCoordinate = HttpClientUtil.doGet("https://api.map.baidu.com/geocoding/v3", map);

        JSONObject jsonObject = JSON.parseObject(shopCoordinate);
        if(!jsonObject.getString("status").equals("0")){
            throw new OrderBusinessException("店铺地址解析失败");
        }

        //数据解析
        JSONObject location = jsonObject.getJSONObject("result").getJSONObject("location");
        String lat = location.getString("lat");
        String lng = location.getString("lng");
        //店铺经纬度坐标
        String shopLngLat = lat + "," + lng;

        map.put("address",address);
        //获取用户收货地址的经纬度坐标
        String userCoordinate = HttpClientUtil.doGet("https://api.map.baidu.com/geocoding/v3", map);

        jsonObject = JSON.parseObject(userCoordinate);
        if(!jsonObject.getString("status").equals("0")){
            throw new OrderBusinessException("收货地址解析失败");
        }

        //数据解析
        location = jsonObject.getJSONObject("result").getJSONObject("location");
        lat = location.getString("lat");
        lng = location.getString("lng");
        //用户收货地址经纬度坐标
        String userLngLat = lat + "," + lng;

        map.put("origin",shopLngLat);
        map.put("destination",userLngLat);
        map.put("steps_info","0");

        //路线规划
        String json = HttpClientUtil.doGet("https://api.map.baidu.com/directionlite/v1/driving", map);

        jsonObject = JSON.parseObject(json);
        if(!jsonObject.getString("status").equals("0")){
            throw new OrderBusinessException("配送路线规划失败");
        }

        //数据解析
        JSONObject result = jsonObject.getJSONObject("result");
        JSONArray jsonArray = (JSONArray) result.get("routes");
        Integer distance = (Integer) ((JSONObject) jsonArray.get(0)).get("distance");

        if(distance > 5000){
            //配送距离超过5000米
            throw new OrderBusinessException("超出配送范围");
        }
    }
    /**
     * 用户下单
     *
     * @param ordersSubmitDTO
     * @return
     */
    @Transactional
    public OrderSubmitVO submitOrder(OrdersSubmitDTO ordersSubmitDTO) {
        Long userId = BaseContext.getCurrentId();
        //异常情况的处理（收货地址为空、购物车为空）
        AddressBook addressBook = addressBookMapper.getById(ordersSubmitDTO.getAddressBookId());
        if (addressBook == null || userId == null || !userId.equals(addressBook.getUserId())) {
            throw new AddressBookBusinessException(MessageConstant.ADDRESS_BOOK_IS_NULL);
        }
        checkOutOfRange(addressBook.getCityName()+addressBook.getDistrictName()+addressBook.getDetail());
        String address = addressBook.getDetail();
        if (address == null || address.trim().isEmpty() || "null".equalsIgnoreCase(address.trim())) {
            throw new AddressBookBusinessException("请填写详细收货地址");
        }
        ShoppingCart shoppingCart = new ShoppingCart();
        shoppingCart.setUserId(userId);

        //查询当前用户的购物车数据
        List<ShoppingCart> shoppingCartList = shoppingCartMapper.list(shoppingCart);
        if (shoppingCartList == null || shoppingCartList.size() == 0) {
            throw new ShoppingCartBusinessException(MessageConstant.SHOPPING_CART_IS_NULL);
        }
        //构造订单数据
        Orders order = new Orders();
        BeanUtils.copyProperties(ordersSubmitDTO,order);
        order.setPhone(addressBook.getPhone());
        order.setAddress(address.trim());
        order.setConsignee(addressBook.getConsignee());
        order.setNumber(String.valueOf(System.currentTimeMillis()));
        order.setUserId(userId);
        order.setStatus(Orders.PENDING_PAYMENT);
        order.setPayStatus(Orders.UN_PAID);
        order.setOrderTime(LocalDateTime.now());

        //向订单表插入1条数据
        orderMapper.insert(order);

        //订单明细数据
        List<OrderDetail> orderDetailList = new ArrayList<>();
        for (ShoppingCart cart : shoppingCartList) {
            OrderDetail orderDetail = new OrderDetail();
            BeanUtils.copyProperties(cart, orderDetail);
            orderDetail.setOrderId(order.getId());
            orderDetailList.add(orderDetail);
        }

        //向明细表插入n条数据
        orderDetailMapper.insertBatch(orderDetailList);

        //清理购物车中的数据
        shoppingCartMapper.deleteByUserId(userId);

        //封装返回结果
        OrderSubmitVO orderSubmitVO = OrderSubmitVO.builder()
                .id(order.getId())
                .orderNumber(order.getNumber())
                .orderAmount(order.getAmount())
                .orderTime(order.getOrderTime())
                .build();

        return orderSubmitVO;
    }

    /**
     * 订单支付
     *
     * @param ordersPaymentDTO
     * @return
     */
    public OrderPaymentVO payment(OrdersPaymentDTO ordersPaymentDTO) throws Exception {
        if (environment.acceptsProfiles(SIMULATED_PAYMENT_PROFILE)) {
            return simulatePayment(ordersPaymentDTO.getOrderNumber());
        }

        // 当前登录用户id
        Long userId = BaseContext.getCurrentId();
        User user = userMapper.getById(userId);

        //调用微信支付接口，生成预支付交易单
        JSONObject jsonObject = weChatPayUtil.pay(
                ordersPaymentDTO.getOrderNumber(), //商户订单号
                WECHAT_DEMO_AMOUNT, // 当前课程演示实际向微信下单的金额，单位元
                "苍穹外卖订单", //商品描述
                user.getOpenid() //微信用户的openid
        );

        if (jsonObject.getString("code") != null && jsonObject.getString("code").equals("ORDERPAID")) {
            throw new OrderBusinessException("该订单已支付");
        }

        OrderPaymentVO vo = jsonObject.toJavaObject(OrderPaymentVO.class);
        vo.setPackageStr(jsonObject.getString("package"));

        return vo;
    }

    private OrderPaymentVO simulatePayment(String orderNumber) {
        Long userId = BaseContext.getCurrentId();
        if (userId == null || orderNumber == null || orderNumber.trim().isEmpty()) {
            throw new OrderBusinessException("缺少登录信息或订单号");
        }
        Orders order = orderMapper.getByNumberAndUserId(orderNumber, userId);
        if (order == null) {
            throw new OrderBusinessException("订单不存在");
        }
        if (Orders.PENDING_PAYMENT.equals(order.getStatus()) && Orders.UN_PAID.equals(order.getPayStatus())) {
            int updated=orderMapper.markSimulatedPaid(order.getId(), userId, Orders.PENDING_PAYMENT, Orders.UN_PAID,
                    Orders.TO_BE_CONFIRMED, Orders.PAID, LocalDateTime.now());
            if (updated == 1) {
                Map<String, Object> message = new HashMap<>();
                message.put("type", 1);
                message.put("orderId", order.getId());
                message.put("content", "订单号：" + orderNumber);
                webSocketServer.sendToAllClient(JSON.toJSONString(message));
            }
            order = orderMapper.getByNumberAndUserId(orderNumber, userId);
        }
        if (order == null || !Orders.PAID.equals(order.getPayStatus())
                || Orders.PENDING_PAYMENT.equals(order.getStatus()) || Orders.CANCELLED.equals(order.getStatus())) {
            throw new OrderBusinessException("订单已超时或当前状态不允许支付");
        }

        OrderPaymentVO vo = new OrderPaymentVO();
        vo.setSimulated(true);
        vo.setOrderId(order.getId());
        vo.setOrderNumber(order.getNumber());
        vo.setOrderAmount(order.getAmount());
        vo.setOrderStatus(order.getStatus());
        vo.setPayStatus(order.getPayStatus());
        vo.setCheckoutTime(order.getCheckoutTime());


        return vo;
    }

    /**
     * 支付成功，修改订单状态
     *
     * @param outTradeNo
     */
    public void paySuccess(String outTradeNo) {

        // 根据订单号查询订单
        Orders ordersDB = orderMapper.getByNumber(outTradeNo);

        // 根据订单id更新订单的状态、支付方式、支付状态、结账时间
        Orders orders = Orders.builder()
                .id(ordersDB.getId())
                .status(Orders.TO_BE_CONFIRMED)
                .payStatus(Orders.PAID)
                .checkoutTime(LocalDateTime.now())
                .build();

        orderMapper.update(orders);

//        Map map = new HashMap<>();
//        map.put("type",1);
//        map.put("orderId",ordersDB.getId());
//        map.put("content","订单号:"+outTradeNo);
//        String json = JSON.toJSONString(map);
//        webSocketServer.sendToAllClient(json);
    }

    public PageResult pageQuery(int pageNum, int pageSize, Integer status) {
        PageHelper.startPage(pageNum, pageSize);
        Long userId = BaseContext.getCurrentId();
        Orders orders = new Orders();
        orders.setUserId(userId);
        orders.setStatus(status);
        Page<Orders> page=orderMapper.pageQueryForUser(orders);
        List<OrderVO> list = new ArrayList();
        if (page != null && page.getTotal() > 0) {
            for (Orders order : page) {
                Long orderId = order.getId();
                List<OrderDetail> orderDetails= orderDetailMapper.getByOrderId(orderId);
                OrderVO orderVO = new OrderVO();
                BeanUtils.copyProperties(order,orderVO);
                orderVO.setOrderDetailList(orderDetails);
                list.add(orderVO);
            }
        }
        return new PageResult(page.getTotal(), list);
    }

    public OrderVO listOrderDetail(Long id) {
        Orders orders = orderMapper.getById(id);
        if (orders == null) {
            throw new OrderBusinessException("订单不存在");
        }
        List<OrderDetail> orderDetails = orderDetailMapper.getByOrderId(id);
        OrderVO orderVO = new OrderVO();
        BeanUtils.copyProperties(orders,orderVO);
        orderVO.setOrderDetailList(orderDetails);
        return orderVO;
    }

    @Override
    public void cancelOrder(Long id) {
        Long userId= BaseContext.getCurrentId();
        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.CANCELLED);
        orders.setId(id);
        orderMapper.update(orders);
    }

    @Override
    @Transactional
    public void repetitionOrder(Long id) {
        Long userId = BaseContext.getCurrentId();

        // 1. 确认这张旧订单属于当前用户
        Orders oldOrder = orderMapper.getByIdAndUserId(id, userId);
        if (oldOrder == null) {
            throw new OrderBusinessException(MessageConstant.ORDER_NOT_FOUND);
        }

        // 2. 查出当时买了哪些菜品和套餐
        List<OrderDetail> details = orderDetailMapper.getByOrderId(id);
        if (details == null || details.isEmpty()) {
            throw new OrderBusinessException("原订单没有商品明细");
        }

        // 3. 把每条订单明细转换成一条购物车记录
        for (OrderDetail detail : details) {
            ShoppingCart cart = new ShoppingCart();

            // 复制菜品 ID、套餐 ID、口味、数量等；跳过旧明细的主键
            BeanUtils.copyProperties(detail, cart, "id");
            cart.setUserId(userId);
            cart.setCreateTime(LocalDateTime.now());

            // 用当前商品的信息，避免沿用旧价格或加入已停售的商品
            if (detail.getDishId() != null) {
                Dish dish = dishMapper.getById(detail.getDishId());
                if (dish == null || !StatusConstant.ENABLE.equals(dish.getStatus())) {
                    throw new OrderBusinessException("原订单中的菜品已停售或不存在");
                }
                cart.setName(dish.getName());
                cart.setImage(dish.getImage());
                cart.setAmount(dish.getPrice());
            } else if (detail.getSetmealId() != null) {
                Setmeal setmeal = setmealMapper.getById(detail.getSetmealId());
                if (setmeal == null || !StatusConstant.ENABLE.equals(setmeal.getStatus())) {
                    throw new OrderBusinessException("原订单中的套餐已停售或不存在");
                }
                cart.setName(setmeal.getName());
                cart.setImage(setmeal.getImage());
                cart.setAmount(setmeal.getPrice());
            } else {
                throw new OrderBusinessException("原订单存在无效的商品明细");
            }

            shoppingCartMapper.insert(cart);
        }
    }

    public PageResult conditionSearch(OrdersPageQueryDTO ordersPageQueryDTO) {
        PageHelper.startPage(ordersPageQueryDTO.getPage(), ordersPageQueryDTO.getPageSize());
        Page<Orders> page = orderMapper.pageQuery(ordersPageQueryDTO);
        List<OrderVO>  list = getOrderVOList(page);
        return new PageResult(page.getTotal(), list);
    }

    public OrderStatisticsVO statistics() {

        int confirmed=orderMapper.countStatus(Orders.CONFIRMED);
        int deliveryInProgress=orderMapper.countStatus(Orders.DELIVERY_IN_PROGRESS);
        int toBeConfirmed=orderMapper.countStatus(Orders.TO_BE_CONFIRMED);
        OrderStatisticsVO orderStatisticsVO = new OrderStatisticsVO();
        orderStatisticsVO.setConfirmed(confirmed);
        orderStatisticsVO.setDeliveryInProgress(deliveryInProgress);
        orderStatisticsVO.setToBeConfirmed(toBeConfirmed);
        return orderStatisticsVO;
    }

    @Override
    @Transactional
    public void confirm(OrdersConfirmDTO ordersConfirmDTO) {
        Long id = ordersConfirmDTO.getId();
        if (id == null) {
            throw new OrderBusinessException("订单 ID 不能为空");
        }
        Orders current = getOrderForStatusChange(id);
        if (!Orders.TO_BE_CONFIRMED.equals(current.getStatus())) {
            throw new OrderBusinessException("当前订单状态不允许接单");
        }

        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.CONFIRMED);
        orderMapper.update(orders);
    }

    @Override
    @Transactional
    public void rejection(OrdersRejectionDTO ordersRejectionDTO) {
        Long id = ordersRejectionDTO.getId();
        String reason = ordersRejectionDTO.getRejectionReason();
        if (id == null || reason == null || reason.trim().isEmpty()) {
            throw new OrderBusinessException("订单 ID 和拒单原因不能为空");
        }

        Orders ordersDB = getOrderForStatusChange(id);
        if (!Orders.TO_BE_CONFIRMED.equals(ordersDB.getStatus())) {
            throw new OrderBusinessException("当前订单状态不允许拒单");
        }

        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.CANCELLED);
        orders.setRejectionReason(reason.trim());
        orders.setCancelTime(LocalDateTime.now());
        Integer payStatus = ordersDB.getPayStatus();
        if (Orders.PAID.equals(payStatus)) {
            if (environment.acceptsProfiles(SIMULATED_PAYMENT_PROFILE)) {
                orders.setPayStatus(Orders.REFUND);
            } else {
                String refundStatus;
                try {
                    String response = weChatPayUtil.refund(ordersDB.getNumber(), ordersDB.getNumber(),
                            WECHAT_DEMO_AMOUNT, WECHAT_DEMO_AMOUNT);
                    JSONObject result = JSON.parseObject(response);
                    refundStatus = result == null ? null : result.getString("status");
                } catch (Exception e) {
                    log.warn("微信退款请求异常，订单号：{}", ordersDB.getNumber(), e);
                    throw new OrderBusinessException("暂时无法确认微信退款结果，请稍后重试");
                }
                if ("SUCCESS".equals(refundStatus)) {
                    orders.setPayStatus(Orders.REFUND);
                } else if (!"PROCESSING".equals(refundStatus)) {
                    throw new OrderBusinessException("微信退款未成功受理，请确认退款状态后重试");
                }
            }
        } else if (!Orders.UN_PAID.equals(payStatus)) {
            throw new OrderBusinessException("当前支付状态不允许终止订单");
        }
        orderMapper.update(orders);
    }

    @Override
    @Transactional
    public void cancel(OrdersCancelDTO ordersCancelDTO) {
        Long id = ordersCancelDTO.getId();
        String reason = ordersCancelDTO.getCancelReason();
        if (id == null || reason == null || reason.trim().isEmpty()) {
            throw new OrderBusinessException("订单 ID 和取消原因不能为空");
        }

        Orders ordersDB = getOrderForStatusChange(id);
        Integer status = ordersDB.getStatus();
        if (!Orders.PENDING_PAYMENT.equals(status)
                && !Orders.CONFIRMED.equals(status)
                && !Orders.DELIVERY_IN_PROGRESS.equals(status)) {
            throw new OrderBusinessException("当前订单状态不允许取消");
        }

        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.CANCELLED);
        orders.setCancelReason(reason.trim());
        orders.setCancelTime(LocalDateTime.now());

        Integer payStatus = ordersDB.getPayStatus();
        if (Orders.PAID.equals(payStatus)) {
            if (environment.acceptsProfiles(SIMULATED_PAYMENT_PROFILE)) {
                orders.setPayStatus(Orders.REFUND);
            } else {
                String refundStatus;
                try {
                    String response = weChatPayUtil.refund(ordersDB.getNumber(), ordersDB.getNumber(),
                            WECHAT_DEMO_AMOUNT, WECHAT_DEMO_AMOUNT);
                    JSONObject result = JSON.parseObject(response);
                    refundStatus = result == null ? null : result.getString("status");
                } catch (Exception e) {
                    log.warn("微信退款请求异常，订单号：{}", ordersDB.getNumber(), e);
                    throw new OrderBusinessException("暂时无法确认微信退款结果，请稍后重试");
                }
                if ("SUCCESS".equals(refundStatus)) {
                    orders.setPayStatus(Orders.REFUND);
                } else if (!"PROCESSING".equals(refundStatus)) {
                    throw new OrderBusinessException("微信退款未成功受理，请确认退款状态后重试");
                }
            }
        } else if (!Orders.UN_PAID.equals(payStatus)) {
            throw new OrderBusinessException("当前支付状态不允许终止订单");
        }
        orderMapper.update(orders);
    }

    private Orders getOrderForStatusChange(Long id) {
        Orders order = orderMapper.getByIdForUpdate(id);
        if (order == null) {
            throw new OrderBusinessException(MessageConstant.ORDER_NOT_FOUND);
        }
        return order;
    }

    @Transactional
    public void delivery(Long id) {
        if (id == null) {
            throw new OrderBusinessException("订单 ID 不能为空");
        }
        Orders current = getOrderForStatusChange(id);
        if (!Orders.CONFIRMED.equals(current.getStatus())) {
            throw new OrderBusinessException("当前订单状态不允许派送");
        }

        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.DELIVERY_IN_PROGRESS);
        orderMapper.update(orders);
    }

    @Transactional
    public void complete(Long id) {
        if (id == null) {
            throw new OrderBusinessException("订单 ID 不能为空");
        }
        Orders current = getOrderForStatusChange(id);
        if (!Orders.DELIVERY_IN_PROGRESS.equals(current.getStatus())) {
            throw new OrderBusinessException("当前订单状态不允许完成");
        }

        Orders orders = new Orders();
        orders.setId(id);
        orders.setStatus(Orders.COMPLETED);
        orderMapper.update(orders);
    }

    @Override
    public void reminder(Long id) {
        Orders order = orderMapper.getById(id);
        if (order == null) {
            throw new OrderBusinessException(MessageConstant.ORDER_NOT_FOUND);
        }
        Map map = new HashMap<>();
        map.put("type",2);
        map.put("orderId",order.getId());
        map.put("content","订单号："+order.getNumber());
        String json = JSON.toJSONString(map);
        webSocketServer.sendToAllClient(json);
    }

    private List<OrderVO> getOrderVOList(Page<Orders> page) {
        // 需要返回订单菜品信息，自定义OrderVO响应结果
        List<OrderVO> orderVOList = new ArrayList<>();

        List<Orders> ordersList = page.getResult();
        if (!CollectionUtils.isEmpty(ordersList)) {
            for (Orders orders : ordersList) {
                // 将共同字段复制到OrderVO
                OrderVO orderVO = new OrderVO();
                BeanUtils.copyProperties(orders, orderVO);
                String orderDishes = getOrderDishesStr(orders);

                // 将订单菜品信息封装到orderVO中，并添加到orderVOList
                orderVO.setOrderDishes(orderDishes);
                orderVOList.add(orderVO);
            }
        }
        return orderVOList;
    }
    /**
     * 根据订单id获取菜品信息字符串
     *
     * @param orders
     * @return
     */
    private String getOrderDishesStr(Orders orders) {
        // 查询订单菜品详情信息（订单中的菜品和数量）
        List<OrderDetail> orderDetailList = orderDetailMapper.getByOrderId(orders.getId());

        // 将每一条订单菜品信息拼接为字符串（格式：宫保鸡丁*3；）
        List<String> orderDishList = orderDetailList.stream().map(x -> {
            String orderDish = x.getName() + "*" + x.getNumber() + ";";
            return orderDish;
        }).collect(Collectors.toList());

        // 将该订单对应的所有菜品信息拼接在一起
        return String.join("", orderDishList);
    }
}
