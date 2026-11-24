package com.unimatelk.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class AppProps {
    @Value("${app.uploads-dir:./uploads}")
    private String uploadsDir;

    @Value("${app.report-threshold:5}")
    private int reportThreshold;

    @Value("${app.report-window-days:7}")
    private int reportWindowDays;

    public String getUploadsDir() { return uploadsDir; }

    public int getReportThreshold() { return reportThreshold; }

    public int getReportWindowDays() { return reportWindowDays; }
}
