package com.box.reservation.ai.resolve;

import com.box.api.coach.CoachDTO;
import com.box.api.coach.CoachFeignClient;
import com.box.common.result.Result;
import com.box.reservation.entity.CoachResolveResult;
import com.box.reservation.entity.CoachResolveResult.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 教练姓名解析器（实体消歧）
 * <p>
 * 作用：学员跟 AI 聊天时常说 "张教练"、"老王"、"唐老师" 而不是全名，
 * 这个类负责把口语化的名字解析成数据库里真实的教练对象，结果分 3 种：
 * - RESOLVED ：唯一命中 1 位教练
 * - AMBIGUOUS：命中多位教练（例如 "唐" 匹配到 ["唐三", "唐伟"]），交给 AI 反问学员
 * - NOT_FOUND：没找到任何匹配教练
 */
@Component
@RequiredArgsConstructor
public class CoachNameResolver {

    private final CoachFeignClient coachFeignClient;

    public CoachResolveResult resolve(String coachName) {
        if (coachName == null || coachName.isBlank()) {
            return notFound();
        }

        Result<List<CoachDTO>> coachsResult = coachFeignClient.selectAllByStatus();
        if (coachsResult == null) {
            return notFound();
        }
        List<CoachDTO> coachs = coachsResult.getData();
        if (coachs == null || coachs.isEmpty()) {
            return notFound();
        }

        // 1. 先用原始输入精确匹配，避免真名为 "老王"/"小李" 的教练被误去前缀
        String trimmed = coachName.trim();
        for (CoachDTO coach : coachs) {
            if (trimmed.equals(coach.getName())) {
                return resolved(coach);
            }
        }

        // 2. 去掉常见口语称呼，提取核心关键词
        trimmed = stripPrefix(trimmed);
        trimmed = stripSuffix(trimmed);
        String key = trimmed.trim();
        if (key.isBlank()) {
            return notFound();
        }

        // 3. 优先精确匹配，同时收集模糊包含候选集
        List<CoachDTO> matched = new ArrayList<>();
        for (CoachDTO coach : coachs) {
            if (key.equals(coach.getName())) {
                return resolved(coach);
            }
            if (coach.getName() != null && coach.getName().contains(key)) {
                matched.add(coach);
            }
        }

        if (matched.size() == 1) {
            return resolved(matched.get(0));
        }
        if (matched.size() > 1) {
            List<String> names = matched.stream().map(CoachDTO::getName).toList();
            return new CoachResolveResult(Status.AMBIGUOUS, null, names);
        }
        return notFound();
    }

    @NonNull
    private static CoachResolveResult resolved(CoachDTO coach) {
        return new CoachResolveResult(Status.RESOLVED, coach, null);
    }

    @NonNull
    private static CoachResolveResult notFound() {
        return new CoachResolveResult(Status.NOT_FOUND, null, null);
    }

    /**
     * 去掉开头常见称呼前缀，例如："老张" -> "张"，"小王" -> "王"
     */
    private String stripPrefix(String s) {
        if (s.length() > 1 && (s.startsWith("老") || s.startsWith("小"))) {
            return s.substring(1);
        }
        return s;
    }

    /**
     * 去掉结尾常见称呼后缀，例如："张教练" -> "张"，"王老师" -> "王"，"李师傅" -> "李"
     */
    private String stripSuffix(String s) {
        if (s.length() > 2 && (s.endsWith("教练") || s.endsWith("老师") || s.endsWith("师傅"))) {
            return s.substring(0, s.length() - 2);
        }
        return s;
    }
}
