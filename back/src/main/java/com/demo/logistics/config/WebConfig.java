package com.demo.logistics.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 把 front / user_front 两个纯静态目录直接挂到 Tomcat 上，不需要 npm 构建。
 * /admin/**  -> front
 * /user/**   -> user_front
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AppProperties props;

    public WebConfig(AppProperties props) {
        this.props = props;
    }

    private String asFileLocation(String dir) {
        Path p = Paths.get(dir).toAbsolutePath().normalize();
        return p.toUri().toString();
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/admin/**")
                .addResourceLocations(asFileLocation(props.getAdminDir()))
                .setCachePeriod(0);
        registry.addResourceHandler("/user/**")
                .addResourceLocations(asFileLocation(props.getUserDir()))
                .setCachePeriod(0);
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/admin", "/admin/index.html");
        registry.addRedirectViewController("/user", "/user/index.html");
        registry.addRedirectViewController("/", "/user/index.html");
    }
}
