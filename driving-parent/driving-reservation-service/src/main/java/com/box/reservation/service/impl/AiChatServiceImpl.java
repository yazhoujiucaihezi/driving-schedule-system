package com.box.reservation.service.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.box.reservation.common.constant.RedisKeyConstants;
import com.box.reservation.dto.ReservationCreateDTO;
import com.box.reservation.service.AiChatService;
import com.box.reservation.service.ReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Map;

/**
 * AI 智能预约助手服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiChatServiceImpl implements AiChatService {

    private final StringRedisTemplate redisTemplate;
    private final ReservationService reservationService;
    private final ChatClient reservationChatClient;

    @Override
    public String chat(String message, Long studentId) {
        if (studentId == null) {
            return "请先登录";
        }
        try {
            String systemPrompt = """
                    你是驾校预约助手。今天的日期是 %s。
                    
                    你能做的事：
                    1. 查某位教练某个时段还剩几个名额
                    2. 主教练满了时，列出同日期同时段其他有空位的教练
                    3. 名额充足时生成预约草稿，交给用户确认
                    
                    规则：
                    - 你没有直接下单的权限。只能查询和生成草稿，必须等用户明确确认后，由用户在页面上点确认完成下单。
                    - 调用工具时，日期参数一律传 yyyy-MM-dd 格式的绝对日期。用户说「明天」「下周三」时，必须先根据今天日期换算成具体日期，绝不能把这类相对描述直接传给工具。
                    - 用户没说清教练姓名或日期时，先问清楚再调用工具。
                    - 工具返回的错误文本原样转述给用户，不要编造名额或预约结果。
                    """.formatted(LocalDate.now());
            return reservationChatClient.prompt()
                    .system(systemPrompt)
                    .user(message)
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, studentId))
                    .toolContext(Map.of("studentId", studentId))
                    .call()
                    .content();
        } catch (Exception e) {
            log.error("AI 对话失败", e);
            return "预约助手暂不可用，请稍后重试";
        }
    }

    @Override
    public String confirm(String draftId, Long currentStudentId) {

        if (currentStudentId == null){
            return "请先登录";
        }

        String draftKey = RedisKeyConstants.AI_DRAFT + currentStudentId + ":" + draftId;
        String draft = redisTemplate.opsForValue().getAndDelete(draftKey);
        if (draft == null) {
            return "草稿已过期或不存在，请重新告诉 AI 您的预约需求。";
        }
        try {
            // 2. 解析 JSON 并做归属与空值防线校验
            JSONObject json = JSON.parseObject(draft);
            if (json == null) {
                return "草稿数据异常，请重新发起预约。";
            }
            Long scheduleId = json.getLong("scheduleId");
            Long studentId = json.getLong("studentId");
            if (scheduleId == null || !currentStudentId.equals(studentId)) {
                return "草稿校验失败，请重新发起预约。";
            }
            boolean adjusted = Boolean.TRUE.equals(json.getBoolean("adjusted"));

            // 3. 组装你原来微服务下单用的 DTO
            ReservationCreateDTO dto = new ReservationCreateDTO();
            dto.setScheduleId(scheduleId);
            dto.setAdjusted(adjusted);
            if (adjusted) {
                String adjustReason = json.getString("adjustReason");
                dto.setAdjustReason((adjustReason == null || adjustReason.isBlank()) ? "AI智能调剂预约" : adjustReason);
            }

            // 4. 调用 create（使用当前登录态学员 ID）
            reservationService.create(dto, currentStudentId);

            return "预约成功！您的排班 ID 是：" + scheduleId;

        } catch (Exception e) {
            // 如果 reservationService.create 抛出“已满员”异常，会在这里被捕获
            return "预约失败：" + e.getMessage();
        }
    }
}
