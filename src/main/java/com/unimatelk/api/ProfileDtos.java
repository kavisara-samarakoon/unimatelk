package com.unimatelk.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
            String instagramUrl,
            String whatsappNumber,
            String contactEmail,
            String xUrl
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
            boolean hasOwnPortrait,
            boolean contactVisible,
            String phone,
            String facebookUrl,
            String instagramUrl,
            String whatsappNumber,
            String contactEmail,
            String xUrl,
            boolean shareWhatsapp,
            boolean shareContactEmail,
            boolean shareX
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
            String facebookUrl,

            @Size(max = 300)
            String instagramUrl,

            Boolean contactVisible,

            @Size(max = 40, message = "Use at most 40 characters for the WhatsApp number.")
            String whatsappNumber,

            @Size(max = 254, message = "Use at most 254 characters for the contact email.")
            String contactEmail,

            @Size(max = 300, message = "Use at most 300 characters for the X profile URL.")
            String xUrl,

            Boolean shareWhatsapp,
            Boolean shareContactEmail,
            Boolean shareX
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UploadResponse(String url, String path) {}
}