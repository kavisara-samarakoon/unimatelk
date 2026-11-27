package com.unimatelk.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public class ProfileDtos {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PublicProfile(
            Long userId,
            String name,
            String campus,
            String degree,
            Integer yearOfStudy,
            String gender,
            String genderPreference,
            String moveInMonth,
            String bio,
            String profilePhotoPath,
            String coverPhotoPath,
            boolean contactVisible,
            String phone,
            String facebookUrl,
            String instagramUrl
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MyProfile(
            Long userId,
            String name,
            String campus,
            String faculty,
            String degree,
            Integer yearOfStudy,
            String gender,
            String genderPreference,
            String moveInMonth,
            String bio,
            String profilePhotoPath,
            String coverPhotoPath,
            boolean contactVisible,
            String phone,
            String facebookUrl,
            String instagramUrl
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UpsertProfileRequest(
            @JsonAlias({"fullName"})
            @Size(max = 200)
            String name,

            @JsonAlias({"university"})
            @Size(max = 120)
            String campus,

            @Size(max = 120)
            String faculty,

            @Size(max = 200)
            String degree,

            @JsonAlias({"year"})
            @Min(1) @Max(10)
            Integer yearOfStudy,

            @Size(max = 20)
            String gender,

            @Size(max = 20)
            String genderPreference,

            @Size(max = 20)
            String moveInMonth,

            @Size(max = 800)
            String bio,

            @Size(max = 50)
            String phone,

            @Size(max = 300)
            @Pattern(regexp = "(?is)^(?!\\s*(?:javascript|data|vbscript):)[^\\r\\n]*$", message = "Invalid URL")
            String facebookUrl,

            @Size(max = 300)
            @Pattern(regexp = "(?is)^(?!\\s*(?:javascript|data|vbscript):)[^\\r\\n]*$", message = "Invalid URL")
            String instagramUrl,

            Boolean contactVisible
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UploadResponse(String url, String path) {}
}