package com.toonmint.config;

import com.toonmint.domain.User;
import com.toonmint.repository.UserRepository;
import com.toonmint.service.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationArguments;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Seeder-ul verifică flagul la runtime: cu `app.demo.enabled=false` nu creează
 * conturi, iar cele rămase dintr-o perioadă anterioară sunt șterse.
 */
class DemoDataSeederTest {

    private static final AppProperties.Demo DISABLED_DEMO = new AppProperties.Demo(
            false, "demo@toonmint.test", "demo12345", 10,
            "operator@toonmint.test", "operator12345", 10);

    @Test
    void removesLeftoverDemoAccountsWhenDisabled() {
        AppProperties properties = mock(AppProperties.class);
        when(properties.demo()).thenReturn(DISABLED_DEMO);
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());

        AccountService accountService = mock(AccountService.class);

        new DemoDataSeeder(properties, userRepository, mock(PasswordEncoder.class), accountService,
                mock(Environment.class)).run(mock(ApplicationArguments.class));

        verify(userRepository).findByEmailIgnoreCase("demo@toonmint.test");
        verify(userRepository).findByEmailIgnoreCase("operator@toonmint.test");
        verify(accountService, never()).deleteAccount((Long) any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void deletesALeftoverDemoAccount() {
        AppProperties properties = mock(AppProperties.class);
        when(properties.demo()).thenReturn(DISABLED_DEMO);
        User leftover = new User("demo@toonmint.test", "hash", "Demo user");
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmailIgnoreCase("demo@toonmint.test")).thenReturn(Optional.of(leftover));
        when(userRepository.findByEmailIgnoreCase("operator@toonmint.test")).thenReturn(Optional.empty());
        AccountService accountService = mock(AccountService.class);

        new DemoDataSeeder(properties, userRepository, mock(PasswordEncoder.class), accountService,
                mock(Environment.class)).run(mock(ApplicationArguments.class));

        verify(accountService).deleteAccount((Long) any());
    }

    @Test
    void keepsTheAccountThatIsTheConfiguredOperator() {
        AppProperties properties = mock(AppProperties.class);
        when(properties.demo()).thenReturn(new AppProperties.Demo(
                false, "admin@toonmint.test", "demo12345", 10,
                "operator@toonmint.test", "operator12345", 10));
        when(properties.admin()).thenReturn(new AppProperties.Admin("admin@toonmint.test", "secret"));
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());

        AccountService accountService = mock(AccountService.class);

        new DemoDataSeeder(properties, userRepository, mock(PasswordEncoder.class), accountService,
                mock(Environment.class)).run(mock(ApplicationArguments.class));

        verify(userRepository, never()).findByEmailIgnoreCase("admin@toonmint.test");
        verify(userRepository).findByEmailIgnoreCase("operator@toonmint.test");
        verify(accountService, never()).deleteAccount((Long) any());
    }

    @Test
    void doesNotCreateNewDemoAccountsOnTheProductionProfile() {
        AppProperties properties = mock(AppProperties.class);
        when(properties.demo()).thenReturn(new AppProperties.Demo(
                true, "demo@toonmint.test", "demo12345", 10,
                "operator@toonmint.test", "operator12345", 10));
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        Environment environment = mock(Environment.class);
        when(environment.acceptsProfiles(Profiles.of("prod"))).thenReturn(true);

        new DemoDataSeeder(properties, userRepository, mock(PasswordEncoder.class), mock(AccountService.class),
                environment).run(mock(ApplicationArguments.class));

        verify(userRepository, never()).save(any());
    }
}
