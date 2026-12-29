package com.sky.mapper;

import com.github.pagehelper.Page;
import com.sky.annotation.AutoFill;
import com.sky.dto.DishPageQueryDTO;
import com.sky.entity.Dish;
import com.sky.enumeration.OperationType;
import com.sky.vo.DishVO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface DishMapper {

    /**
     * 根据分类id查询菜品数量
     * @param categoryId
     * @return
     */

    @Select("select count(id) from dish where category_id = #{categoryId}")
    Integer countByCategoryId(Long categoryId);
    @AutoFill(value = OperationType.INSERT)
    void insert(Dish dish);

    Page<DishVO> pageQuery(DishPageQueryDTO dishPageQueryDTO);
    @Select("select * from dish where id =#{id}")
    Dish getById(Long id);
    @Delete("delete from dish  where id=#{id}")
    void deleteById(Long id);
    @AutoFill(value = OperationType.UPDATE)
    void update(Dish dish);
    @Select("select *from dish where category_id=#{categoryId}")
    List<Dish> getByCategoryId(Long categoryId);

    List<Dish> list(Dish dish);

    @Select("select d.* from setmeal_dish sd " +
            "left join dish d on d.id = sd.dish_id " +
            "where sd.setmeal_id = #{setmealId}")
    List<Dish> getBySetmealId(@Param("setmealId") Long setmealId);

    Integer countByMap(Map map);
}
