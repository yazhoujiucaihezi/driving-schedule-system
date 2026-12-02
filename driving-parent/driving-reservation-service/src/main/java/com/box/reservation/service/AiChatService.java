package com.box.reservation.service;

/**
 * AI 智能预约助手服务
 */
public interface AiChatService {

    /** 学员与 AI 预约助手对话 */
    String chat(String message, Long studentId);

    /** 确认 AI 生成的预约草稿并完成下单 */
    String confirm(String draftId, Long studentId);
}
