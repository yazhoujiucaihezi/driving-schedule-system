package com.box.reservation.ai.tool;

import com.alibaba.fastjson.JSONObject;
import com.box.api.coach.CoachDTO;
import com.box.api.coach.CoachFeignClient;
import com.box.api.schedule.ScheduleDTO;
import com.box.api.schedule.ScheduleFeignClient;
import com.box.api.student.StudentDTO;
import com.box.api.student.StudentFeignClient;
import com.box.common.result.Result;
import com.box.reservation.ai.resolve.CoachNameResolver;
import com.box.reservation.common.constant.RedisKeyConstants;
import com.box.reservation.dto.ai.AiToolParams;
import com.box.reservation.dto.ai.SecureQueryScheduleParam;
import com.box.reservation.entity.CoachResolveResult;
import com.box.reservation.service.impl.ReservationServiceImpl;
import com.box.reservation.vo.ReservationOptionVO;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class ScheduleTools {

    private final CoachFeignClient coachFeignClient;
    private final CoachNameResolver coachNameResolver;
    private final StringRedisTemplate stringRedisTemplate;
    private final ScheduleFeignClient scheduleFeignClient;
    private final StudentFeignClient studentFeignClient;
    private final ReservationServiceImpl reservationService;
    @Tool(description = "查询指定教练在指定日期和时段的剩余可预约名额。适用于学员询问某位教练某天上午/下午有没有空位。")
    public String querySchedule(AiToolParams params, ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            return "未登录，请先登录";
        }
        Map<String, Object> context = toolContext.getContext();
        Long studentId = (Long) context.get("studentId");
        if (studentId == null){
            return "未登录，请先登录";
        }
        if (params == null) {
            return "查询参数不能为空";
        }

        try {
            SecureQueryScheduleParam build = SecureQueryScheduleParam.build(params, studentId);
            String coachName = build.coachName();
            CoachResolveResult resolved = coachNameResolver.resolve(coachName);
            if (resolved.status() == CoachResolveResult.Status.AMBIGUOUS) {
                return "找到多位匹配教练：" + String.join("、", resolved.candidates()) + "，请确认您要查询哪一位？";
            }
            if (resolved.status() != CoachResolveResult.Status.RESOLVED || resolved.coach() == null) {
                return "未找到教练「" + coachName + "」，请确认名字是否正确";
            }
            CoachDTO data = resolved.coach();
            String name = data.getName();
            LocalDate date = build.date();
            String timeSlot = build.timeSlot();
            Result<Long> result = coachFeignClient.getCountByName(name, date, timeSlot);
            Long count = result == null ? null : result.getData();
            if (count == null || count <= 0){
                return "当前"+ name + "教练已经没有名额啦！";
            }
            return "当前" + name + "教练还有" + count + "个名额！";
        } catch (Exception e) {
            return "查询失败：" + e.getMessage();
        }

    }

    @Tool(description = "查询指定日期和时段内所有有空位的可调剂教练及剩余名额。适用于主教练已满，或学员询问该时段还有哪些教练可约时调用。")
    public String queryAdjustableCoaches(AiToolParams params, ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            return "未登录，请先登录";
        }
        Object studentId = toolContext.getContext().get("studentId");
        if (studentId == null){
            return "未登录，请先登录";
        }
        if (params == null) {
            return "查询参数不能为空";
        }

        ReservationOptionVO options = null;
        try {
            SecureQueryScheduleParam build = SecureQueryScheduleParam.build(params, (Long) studentId);
            LocalDate date = build.date();
            String timeSlot = build.timeSlot();
            options = reservationService.getOptions((Long) studentId, date, timeSlot);
        } catch (Exception e) {
            return "查询失败:"+e.getMessage();
        }
        List<ReservationOptionVO.AdjustOption> adjustOptions = options == null ? null : options.getAdjustOptions();
        if (adjustOptions == null || adjustOptions.isEmpty()) {
            return "没有教练有空";
        }
        String collect = adjustOptions.stream().map(o -> o.getCoachName() + ".还剩" + o.getRemainCount() + "个名额")
                .collect(Collectors.joining("\n"));
        if (collect.isEmpty()){
            return "没有教练有空";
        }
        return "有空的教练有"+ collect;
    }

    @Tool(description = "为学员生成指定教练、日期和时段的预约草稿（不会直接正式提交预约），返回2分钟内有效的确认凭证[DRAFT_xxx]。仅在学员明确表达预约意向时调用，回复学员时必须原样保留[DRAFT_xxx]凭证。")
    public String createReservationDraft(AiToolParams params, ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            return "未登录，请先登录";
        }
        Long studentId = (Long) toolContext.getContext().get("studentId");
        if (studentId == null) {
            return "未登录，请先登录";
        }
        if (params == null) {
            return "预约参数不能为空";
        }

        boolean adjusted = false;

        try {
            Result<StudentDTO> studentResult = studentFeignClient.getById(studentId);
            StudentDTO student = studentResult == null ? null : studentResult.getData();
            if (student == null){
                return "学生不存在";
            }
            SecureQueryScheduleParam build = SecureQueryScheduleParam.build(params, (Long) studentId);

            CoachResolveResult resolved = coachNameResolver.resolve(build.coachName());
            if (resolved.status() == CoachResolveResult.Status.AMBIGUOUS) {
                return "找到多位匹配教练：" + String.join("、", resolved.candidates()) + "，请确认您要预约哪一位？";
            }
            if (resolved.status() != CoachResolveResult.Status.RESOLVED || resolved.coach() == null) {
                return "未找到教练「" + build.coachName() + "」，请确认名字是否正确";
            }
            CoachDTO coach = resolved.coach();

            Result<Long> remainResult = coachFeignClient.getCountByName(coach.getName(), build.date(), build.timeSlot());
            Long remain = remainResult == null ? null : remainResult.getData();

            if (remain == null || remain <= 0) {
                return "教练「" + coach.getName() + "」在该时段已无空位，建议换个时间或其他教练";
            }

            Result<ScheduleDTO> scheduleResult =
                    scheduleFeignClient.getByCoach(coach.getId(), build.date(), build.timeSlot());
            ScheduleDTO schedule = scheduleResult == null ? null : scheduleResult.getData();
            if (schedule == null) {
                return "教练「" + coach.getName() + "」在该时段没有排班";
            }
            Long mainCoachId = student.getMainCoachId();
            if (mainCoachId == null){
                return "该学生没有主教练";
            }
            if (!mainCoachId.equals(coach.getId())){
                adjusted = true;
            }
                String draftId = UUID.randomUUID().toString();
            // 存 JSON，字段名要和 AiChatServiceImpl#confirm 里取的一致
            JSONObject draftJson = new JSONObject();
            draftJson.put("studentId", studentId);
            draftJson.put("scheduleId", schedule.getId());
            draftJson.put("date", build.date().toString());
            draftJson.put("timeSlot", build.timeSlot());
            draftJson.put("coachName", coach.getName());
            draftJson.put("adjusted", adjusted);
            if (adjusted) {
                draftJson.put("adjustReason", "AI智能调剂预约");
            }
            String value = draftJson.toJSONString();
            stringRedisTemplate.opsForValue()
                    .set(RedisKeyConstants.AI_DRAFT + studentId + ":" + draftId,
                            value, 2, TimeUnit.MINUTES);

            return String.format("草稿已生成：%s %s %s，教练 %s，剩余 %d 个名额。2 分钟内确认有效，凭证：[DRAFT_%s]",
                    adjusted ? "(调剂预约)" : "",
                    build.date(),
                    "MORNING".equals(build.timeSlot()) ? "上午" : "下午",
                    coach.getName(),
                    remain,
                    draftId);
        } catch (Exception e) {
            return "创建草稿失败：" + e.getMessage();
        }
    }

}

