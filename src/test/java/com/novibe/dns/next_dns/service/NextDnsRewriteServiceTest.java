package com.novibe.dns.next_dns.service;

import com.novibe.common.exception.ProfileSetupException;
import com.novibe.common.service.ExcludeRedirectCheckService;
import com.novibe.dns.next_dns.http.NextDnsRewriteClient;
import com.novibe.dns.next_dns.http.dto.request.CreateRewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.RewriteDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyList;

@ExtendWith(MockitoExtension.class)
class NextDnsRewriteServiceTest {

    @Mock
    private NextDnsRewriteClient nextDnsRewriteClient;

    @Mock
    private ExcludeRedirectCheckService excludeRedirectCheckService;

    @InjectMocks
    private NextDnsRewriteService nextDnsRewriteService;

    @Test
    void rejectsOverflowBeforeChangingExistingRewrites() {
        List<RewriteDto> existing = IntStream.range(0, 500)
                .mapToObj(i -> new RewriteDto("id-" + i, "existing-" + i + ".example", "1.2.3.4"))
                .toList();
        when(nextDnsRewriteClient.fetchRewrites()).thenReturn(existing);

        Map<String, CreateRewriteDto> incoming = new HashMap<>();
        incoming.put("new.example", new CreateRewriteDto("new.example", "5.6.7.8"));

        ProfileSetupException exception = assertThrows(ProfileSetupException.class,
                () -> nextDnsRewriteService.cleanupOutdatedAndExcluded(incoming, Set.of("new.example")));

        assertTrue(exception.getMessage().contains("501 rewrites"));
        assertTrue(exception.getMessage().contains("limit is 500"));
        assertTrue(exception.getMessage().contains("No existing rewrites were changed"));
        verify(nextDnsRewriteClient, never()).deleteRewritesByIds(anyList());
    }

    @Test
    void allowsExactlyFiveHundredPlannedRewrites() {
        List<RewriteDto> existing = IntStream.range(0, 499)
                .mapToObj(i -> new RewriteDto("id-" + i, "existing-" + i + ".example", "1.2.3.4"))
                .toList();
        when(nextDnsRewriteClient.fetchRewrites()).thenReturn(existing);

        CreateRewriteDto newRewrite = new CreateRewriteDto("new.example", "5.6.7.8");
        Map<String, CreateRewriteDto> incoming = new HashMap<>();
        incoming.put(newRewrite.name(), newRewrite);

        List<CreateRewriteDto> result =
                nextDnsRewriteService.cleanupOutdatedAndExcluded(incoming, Set.of("new.example"));

        assertEquals(List.of(newRewrite), result);
        verify(nextDnsRewriteClient, never()).deleteRewritesByIds(anyList());
    }
}
