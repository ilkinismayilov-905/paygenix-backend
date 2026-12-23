package com.example.paygenix.controller;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.example.paygenix.admin.AdminPage;
import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.CreateProblemReportRequest;
import com.example.paygenix.dto.response.CreateProblemReportResponse;
import com.example.paygenix.dto.response.ProblemReportResponse;
import com.example.paygenix.entity.ProblemReport;
import com.example.paygenix.service.ProblemReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/v1/reports")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Problem Reporting", description = "APIs for submitting and viewing user problem reports/tickets")
@SecurityRequirement(name = "bearerAuth")
public class ProblemReportController {

    private final ProblemReportService service;

    @Operation(
            summary = "Create a problem report",
            description = "Submits a new issue or feedback report to the support system."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Problem report created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid report data"),
            @ApiResponse(responseCode = "401", description = "Unauthorized access"),
            @ApiResponse(responseCode = "429", description = "More than 10 reports in a day (PROBLEM_REPORT_LIMIT), with Retry-After")
    })
    @PostMapping
    public ResponseEntity<ApiResponseData<CreateProblemReportResponse>> createProblemReport(
            @RequestBody @Valid CreateProblemReportRequest request
    ) {
        log.info("Creating a new problem report with category: {}", request.category());
        ProblemReport saved = service.create(request);

        CreateProblemReportResponse response = new CreateProblemReportResponse(
                saved.getId(),
                saved.getStatus().name(),
                saved.getCreatedAt()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseData.build(
                HttpStatus.CREATED,
                "Problem report submitted successfully",
                response
        ));
    }

    @Operation(
            summary = "Get all problem reports",
            description = "Problem reports of all users (admin only). Newest first, in pages."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Reports retrieved successfully"),
            @ApiResponse(responseCode = "401", description = "Unauthorized access")
    })
    @PreAuthorize("hasRole('ADMIN_ROLE')")
    @GetMapping
    public ResponseEntity<ApiResponseData<AdminPage<ProblemReportResponse>>> getAllReports(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        log.info("Fetching all problem reports (admin)");
        AdminPage<ProblemReportResponse> reports = service.getAllReports(page, size);

        return ResponseEntity.ok(ApiResponseData.build(
                HttpStatus.OK,
                "Successfully fetched all problem reports",
                reports
        ));
    }
}