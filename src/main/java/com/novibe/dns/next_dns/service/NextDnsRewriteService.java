package com.novibe.dns.next_dns.service;

import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.config.EnvironmentVariables;
import com.novibe.common.exception.ProfileSetupException;
import com.novibe.common.service.ExcludeRedirectCheckService;
import com.novibe.common.util.HostsCompressor;
import com.novibe.common.util.Log;
import com.novibe.dns.next_dns.http.NextDnsRewriteClient;
import com.novibe.dns.next_dns.http.dto.request.CreateRewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.RewriteDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.Objects.nonNull;

@Service
@RequiredArgsConstructor
public class NextDnsRewriteService {

    private static final int MAX_REWRITES = 500;

    private final NextDnsRewriteClient nextDnsRewriteClient;
    private final ExcludeRedirectCheckService excludeRedirectCheckService;

    public Map<String, CreateRewriteDto> buildNewRewrites(List<BypassRoute> overrides) {
        Map<String, CreateRewriteDto> rewriteDtos = new java.util.HashMap<>();
        overrides.forEach(route -> rewriteDtos.putIfAbsent(route.website(), new CreateRewriteDto(route.website(), route.ip())));
        return rewriteDtos;
    }

    public List<CreateRewriteDto> cleanupOutdatedAndExcluded(
            Map<String, CreateRewriteDto> newRewriteRequests,
            Set<String> sourceDomains) {
        List<RewriteDto> existingRewrites = getExistingRewrites();

        /*
         * Compression is a full replacement because NextDNS applies parent rewrites to
         * subdomains. Only rebuild the whole list when every existing entry is represented
         * by the current sources (or explicitly excluded); otherwise preserve unrelated
         * user-created rewrites and use the incremental path below.
         */
        boolean allExistingRewritesAreManaged = existingRewrites.stream()
                .allMatch(rewrite -> sourceDomains.contains(rewrite.name())
                        || excludeRedirectCheckService.shouldExclude(rewrite.name()));

        if (allExistingRewritesAreManaged && isRequiresCompression(existingRewrites)) {
            newRewriteRequests.keySet().removeIf(excludeRedirectCheckService::shouldExclude);
            ensureWithinRewriteLimit(newRewriteRequests.size());

            Log.common("Existing rewrites are source-managed; replacing %s entries with the compressed source set."
                    .formatted(existingRewrites.size()));
            nextDnsRewriteClient.deleteRewritesByIds(existingRewrites.stream().map(RewriteDto::id).toList());
            return List.copyOf(newRewriteRequests.values());
        }

        List<String> outdatedIds = new ArrayList<>();
        List<String> ignoredIds = new ArrayList<>();

        for (RewriteDto existingRewrite : existingRewrites) {
            String domain = existingRewrite.name();
            String oldIp = existingRewrite.content();
            if (excludeRedirectCheckService.shouldExclude(domain)) {
                ignoredIds.add(existingRewrite.id());
                newRewriteRequests.remove(domain);
                continue;
            }
            CreateRewriteDto request = newRewriteRequests.get(domain);
            if (nonNull(request) && !request.content().equals(oldIp)) {
                outdatedIds.add(existingRewrite.id());
            } else {
                newRewriteRequests.remove(domain);
            }
        }
        newRewriteRequests.keySet().removeIf(excludeRedirectCheckService::shouldExclude);

        int resultingRewriteCount = existingRewrites.size()
                - outdatedIds.size()
                - ignoredIds.size()
                + newRewriteRequests.size();
        ensureWithinRewriteLimit(resultingRewriteCount);

        if (!outdatedIds.isEmpty()) {
            Log.io("Removing %s outdated rewrites from NextDNS".formatted(outdatedIds.size()));
            nextDnsRewriteClient.deleteRewritesByIds(outdatedIds);
        }
        if (!ignoredIds.isEmpty()) {
            Log.io("Removing %s excluded rewrites from NextDNS".formatted(ignoredIds.size()));
            nextDnsRewriteClient.deleteRewritesByIds(ignoredIds);
        }
        return List.copyOf(newRewriteRequests.values());
    }

    private void ensureWithinRewriteLimit(int projectedCount) {
        if (projectedCount > MAX_REWRITES) {
            throw new ProfileSetupException(
                    "NextDNS rewrite limit would be exceeded: the planned profile would contain %s rewrites, "
                            .formatted(projectedCount)
                            + "but the limit is %s. Enable COMPRESS=true or remove obsolete rewrites manually. "
                            .formatted(MAX_REWRITES)
                            + "No existing rewrites were changed by this run.");
        }
    }

    public List<RewriteDto> getExistingRewrites() {
        Log.io("Fetching existing rewrites from NextDNS");
        return nextDnsRewriteClient.fetchRewrites();
    }

    public void saveRewrites(List<CreateRewriteDto> createRewriteDtos) {
        Log.io("Saving %s new rewrites to NextDNS...".formatted(createRewriteDtos.size()));
        nextDnsRewriteClient.saveRewrites(createRewriteDtos);
    }

    public void removeAll() {
        Log.io("Fetching existing rewrites from NextDNS");
        List<RewriteDto> list = nextDnsRewriteClient.fetchRewrites();
        List<String> ids = list.stream().map(RewriteDto::id).toList();
        Log.io("Removing rewrites from NextDNS");
        nextDnsRewriteClient.deleteRewritesByIds(ids);
    }

    public boolean isRequiresCompression(List<RewriteDto> existingRewrites) {
        if (EnvironmentVariables.COMPRESS) {

            ArrayList<BypassRoute> routes = existingRewrites.stream()
                    .map(rewriteDto -> new BypassRoute(rewriteDto.content(), rewriteDto.name()))
                    .collect(Collectors.toCollection(ArrayList::new));
            HostsCompressor.compress(routes);

            return existingRewrites.size() != routes.size();
        }
        return false;
    }

}
