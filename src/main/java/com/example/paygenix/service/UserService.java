package com.example.paygenix.service;

import com.example.paygenix.admin.AdminPage;
import com.example.paygenix.mapper.UserMapper;
import com.example.paygenix.dto.response.UserResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Service
@RequiredArgsConstructor
@Transactional
@Slf4j
public class UserService {
    private final UserRepository userRepository;
    private final UserMapper mapper;


    public AdminPage<UserResponse> getAll(int page, int size) {
        return AdminPage.of(userRepository.findAllBy(AdminPage.newestFirst(page, size)), mapper::mapToUserResponseList);
    }

    public User getById(Long id) {
        log.info("Getting user by id: {}", id);
        User user = userRepository.findById(id)
                .orElseThrow(()-> new UsernameNotFoundException("User not found"));
        return user;
    }

    public User getByEmail(String email) {
        log.debug("Getting user by email");
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));

        return user;
    }
}
