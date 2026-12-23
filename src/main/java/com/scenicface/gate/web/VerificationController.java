package com.scenicface.gate.web;

import com.scenicface.gate.model.ItemsResponse;
import com.scenicface.gate.model.VerificationRecord;
import com.scenicface.gate.service.VerificationService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/verifications")
public class VerificationController {

    private final VerificationService verificationService;

    public VerificationController(VerificationService verificationService) {
        this.verificationService = verificationService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public VerificationRecord verify(
            @RequestParam(value = "image", required = false) MultipartFile image,
            @RequestParam(value = "ticketCode", required = false) String ticketCode,
            @RequestParam(value = "gateId", required = false) String gateId) {
        return verificationService.verify(MultipartSupport.readBytes(image), ticketCode, gateId);
    }

    @GetMapping
    public ItemsResponse<VerificationRecord> list(
            @RequestParam(value = "limit", required = false) String limit) {
        List<VerificationRecord> items = verificationService.listVerifications(RequestLimits.parse(limit));
        return new ItemsResponse<>(items);
    }
}
