package com.minidmp.api;

import com.minidmp.scheduler.JobScheduleRequest;
import com.minidmp.scheduler.JobSchedulerService;
import jakarta.validation.Valid;
import org.quartz.SchedulerException;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务调度中心 API：支持 Quartz 定时任务 CRUD、立即执行、暂停/恢复及执行历史查询。
 */
@RestController
@RequestMapping("/api/v1/scheduler")
public class SchedulerController {

    private final JobSchedulerService schedulerService;

    public SchedulerController(JobSchedulerService schedulerService) {
        this.schedulerService = schedulerService;
    }

    @GetMapping("/jobs")
    public Map<String, Object> listJobs() throws SchedulerException {
        return ok(Map.of("items", schedulerService.listJobs()));
    }

    @PostMapping("/jobs")
    public Map<String, Object> saveJob(@Valid @RequestBody JobScheduleRequest req) throws SchedulerException {
        return ok(schedulerService.saveCronJob(req));
    }

    @PostMapping("/jobs/{jobName}/trigger")
    public Map<String, Object> triggerNow(@PathVariable String jobName) throws SchedulerException {
        schedulerService.triggerNow(jobName);
        return ok(Map.of("triggered", jobName));
    }

    @PostMapping("/jobs/{jobName}/pause")
    public Map<String, Object> pause(@PathVariable String jobName) throws SchedulerException {
        schedulerService.pauseJob(jobName);
        return ok(Map.of("paused", jobName));
    }

    @PostMapping("/jobs/{jobName}/resume")
    public Map<String, Object> resume(@PathVariable String jobName) throws SchedulerException {
        schedulerService.resumeJob(jobName);
        return ok(Map.of("resumed", jobName));
    }

    @DeleteMapping("/jobs/{jobName}")
    public Map<String, Object> delete(@PathVariable String jobName) throws SchedulerException {
        schedulerService.deleteJob(jobName);
        return ok(Map.of("deleted", jobName));
    }

    @GetMapping("/logs")
    public Map<String, Object> logs(@RequestParam(required = false) String jobName,
                                    @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", schedulerService.listExecutionLogs(jobName, limit)));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
