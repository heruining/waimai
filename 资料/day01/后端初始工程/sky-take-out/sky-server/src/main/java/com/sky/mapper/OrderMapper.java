package com.sky.mapper;

import com.github.pagehelper.Page;
import com.sky.dto.GoodsSalesDTO;
import com.sky.dto.OrdersPageQueryDTO;
import com.sky.entity.Orders;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface OrderMapper {
    /**
     * 插入订单数据
     * @param order
     */
    void insert(Orders order);

    /**
     * 根据订单号查询订单
     * @param orderNumber
     */
    @Select("select * from orders where number = #{orderNumber}")
    Orders getByNumber(String orderNumber);

    @Select("select * from orders where number = #{number} and user_id = #{userId}")
    Orders getByNumberAndUserId(@Param("number") String number, @Param("userId") Long userId);

    @Update("update orders set status = #{newStatus}, pay_status = #{newPayStatus}, " +
            "checkout_time = #{checkoutTime} where id = #{id} and user_id = #{userId} " +
            "and status = #{oldStatus} and pay_status = #{oldPayStatus} " +
            "and order_time > date_sub(#{checkoutTime}, interval 15 minute)")
    int markSimulatedPaid(@Param("id") Long id, @Param("userId") Long userId,
                          @Param("oldStatus") Integer oldStatus, @Param("oldPayStatus") Integer oldPayStatus,
                          @Param("newStatus") Integer newStatus, @Param("newPayStatus") Integer newPayStatus,
                          @Param("checkoutTime") LocalDateTime checkoutTime);

    @Update("update orders set status = #{cancelled}, cancel_reason = '支付超时，自动取消', " +
            "cancel_time = #{now} where status = #{pending} and pay_status = #{unpaid} " +
            "and order_time <= date_sub(#{now}, interval 15 minute)")
    int cancelExpiredUnpaid(@Param("pending") Integer pending, @Param("unpaid") Integer unpaid,
                          @Param("cancelled") Integer cancelled, @Param("now") LocalDateTime now);

    /**
     * 修改订单信息
     * @param orders
     */
    void update(Orders orders);

    Page<Orders> pageQueryForUser(Orders orders);
    @Select("select * from orders where id=#{id}")
    Orders getById(Long id);

    @Select("select * from orders where id = #{id} for update")
    Orders getByIdForUpdate(@Param("id") Long id);

    @Select("select * from orders where id = #{id} and user_id = #{userId}")
    Orders getByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    Page<Orders> pageQuery(OrdersPageQueryDTO ordersPageQueryDTO);
    @Select("select count(*) from orders where status=#{status}")
    int countStatus(Integer status);
    @Select("select * from orders where status=#{status} and order_time< #{time}")
    List<Orders> getByStatusAndOrderTime(Integer status, LocalDateTime time);

    Double sumOrderAmountsByCriteria(Map map);

    Integer countOrdersByCriteria(Map map);
    @Select("select count(*) from orders")
    int totalCount();

    List<GoodsSalesDTO> getSalesTop10(LocalDate begin, LocalDate end);
}
