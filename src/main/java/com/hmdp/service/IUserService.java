package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserProfileDTO;
import com.hmdp.entity.User;

import javax.servlet.http.HttpSession;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author G-egg
 * @since 2026-11-26
 */
public interface IUserService extends IService<User> {


    /**
     * 发送手机验证码
     */
    Result sendCode(String phone, HttpSession session);


    /**
     * 登录功能
     */
    Result login(LoginFormDTO loginForm, HttpSession session);

    Result sign();

    Result logout(String token);

    Result signCount();

    Result setPassword(LoginFormDTO loginFormDTO);

    Result resetPassword(LoginFormDTO loginFormDTO);

    Result saveMe(UserProfileDTO userProfileDTO);
}
