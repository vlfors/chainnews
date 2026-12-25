package dev.vlfors.chainnews.stack;

import org.springframework.boot.SpringBootVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/stack")
class StackInfoController {

    @GetMapping
    StackInfo info() {
        return new StackInfo(Runtime.version().toString(), SpringBootVersion.getVersion(), "chainnews");
    }

    record StackInfo(String javaRuntime, String springBoot, String application) {}
}
