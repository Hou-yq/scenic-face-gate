package com.scenicface.gate.web;

import com.scenicface.gate.model.EnrollmentDeleteResponse;
import com.scenicface.gate.model.EnrollmentListItem;
import com.scenicface.gate.model.EnrollmentResponse;
import com.scenicface.gate.model.ItemsResponse;
import com.scenicface.gate.service.EnrollmentService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/enrollments")
public class EnrollmentController {

    private final EnrollmentService enrollmentService;

    public EnrollmentController(EnrollmentService enrollmentService) {
        this.enrollmentService = enrollmentService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public EnrollmentResponse enroll(
            @RequestParam(value = "image", required = false) MultipartFile image,
            @RequestParam(value = "ticketCode", required = false) String ticketCode,
            @RequestParam(value = "consent", required = false) String consent,
            @RequestParam(value = "consentVersion", required = false) String consentVersion,
            @RequestParam(value = "validFrom", required = false) String validFrom,
            @RequestParam(value = "validTo", required = false) String validTo,
            @RequestParam(value = "maxEntries", required = false) String maxEntries) {
        return enrollmentService.enroll(MultipartSupport.readBytes(image), ticketCode, consent,
                consentVersion, validFrom, validTo, maxEntries);
    }

    @GetMapping
    public ItemsResponse<EnrollmentListItem> list() {
        List<EnrollmentListItem> items = enrollmentService.listEnrollments();
        return new ItemsResponse<>(items);
    }

    @DeleteMapping("/{enrollmentId}")
    public EnrollmentDeleteResponse delete(@PathVariable("enrollmentId") String enrollmentId) {
        return enrollmentService.deleteEnrollment(enrollmentId);
    }
}
