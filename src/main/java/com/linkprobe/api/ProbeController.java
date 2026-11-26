package com.linkprobe.api;

import com.linkprobe.domain.ProbeModels.AcceptedTask;
import com.linkprobe.domain.ProbeModels.TaskView;
import com.linkprobe.domain.ProbeModels.TaskSummary;
import java.util.List;
import com.linkprobe.service.ProbeService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

/** 对外任务接口：提交只负责接收，执行进度与最终结果通过查询获取。 */
@RestController
@RequestMapping("/api/v1/probe-tasks")
public class ProbeController {
    private final ProbeService service;

    public ProbeController(ProbeService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<AcceptedTask> create(@Valid @RequestBody CreateProbeRequest request) {
        var task = service.submit(request);
        // 仓储事务已提交后才返回 202；表示任务已持久化接收，不表示目标连接成功。
        return ResponseEntity.accepted().location(URI.create("/api/v1/probe-tasks/" + task.taskId())).body(task);
    }

    @GetMapping("/{taskId}")
    public TaskView find(@PathVariable UUID taskId) { return service.find(taskId); }

    @GetMapping
    public List<TaskSummary> recent(@RequestParam(defaultValue = "20") int limit) {
        // limit 在服务层限定为 1~50，避免一次响应加载全部历史结果。
        return service.recent(limit);
    }
}
