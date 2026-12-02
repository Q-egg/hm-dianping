package com.hmdp.mapper;

import com.hmdp.entity.SeckillVoucher;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/**
 * <p>
 * 秒杀优惠券表，与优惠券是一对一关系 Mapper 接口
 * </p>
 *
 * @author G-egg
 * @since 2026-11-26
 */
public interface SeckillVoucherMapper extends BaseMapper<SeckillVoucher> {

    @Select("SELECT sv.* FROM tb_seckill_voucher sv JOIN tb_voucher v ON v.id = sv.voucher_id "
            + "WHERE v.id = #{id} AND v.type = 1 AND v.status = 1")
    SeckillVoucher findOnSale(@Param("id") Long id);

}
