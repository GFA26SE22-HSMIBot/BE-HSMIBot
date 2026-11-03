package com.hsmibot.support;

import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.ConfigDataResource;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Test-only: application.properties imports {@code optional:file:.env[.properties]} relative to the working
 * directory, which is the repository root under Maven. Spring always asks this resolver before its standard file
 * resolver, so test runs resolve that import (and its profile variants) to nothing and never open the file.
 */
public class NoDotenvConfigDataLocationResolver implements ConfigDataLocationResolver<ConfigDataResource> {
    private static final Pattern DOTENV = Pattern.compile("file:(?:.*[/\\\\])?\\.env(?:\\[[^]]*])?");

    @Override
    public boolean isResolvable(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return DOTENV.matcher(location.getValue()).matches();
    }

    @Override
    public List<ConfigDataResource> resolve(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return List.of();
    }
}
