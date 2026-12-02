package com.box.reservation.controller;

import com.box.common.web.utils.UserContext;
import com.box.reservation.service.AiChatService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/reservations/ai")
@RequiredArgsConstructor
public class AiChatController {

    private final AiChatService aiChatService;

    @GetMapping("/chat")
    public String chat(@RequestParam String message) {
        Long studentId = UserContext.getRelatedId();
        return aiChatService.chat(message, studentId);
    }

    @PostMapping("/confirm")
    public String confirm(@RequestParam String draftId) {
        Long studentId = UserContext.getRelatedId();
        return aiChatService.confirm(draftId, studentId);
    }

}