package com.unimatelk.api;

import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.StudentDirectory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class StudentDirectoryController {
    private final CurrentUserService current;
    private final StudentDirectory directory;

    public StudentDirectoryController(CurrentUserService current, StudentDirectory directory) {
        this.current = current;
        this.directory = directory;
    }

    record OwnId(String publicId) {}

    @GetMapping("/me/public-id")
    ResponseEntity<OwnId> ownId(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new OwnId(directory.ownId(current.requireUser(authentication))));
    }

    @GetMapping("/discover")
    ResponseEntity<StudentDirectory.SearchResult> discover(Authentication authentication,
            @RequestParam(required = false) String publicId, @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(directory.discover(current.requireUser(authentication), publicId, keyword, page));
    }
}
