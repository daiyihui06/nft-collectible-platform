package com.nft.platform.service;

import com.nft.platform.dto.AuthDtos;
import com.nft.platform.entity.Notification;
import com.nft.platform.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 站内通知服务：写入通知、查询我的通知、全部标记已读。 */
@Service
public class NotificationService {

    private static final int MAX_TITLE = 100;
    private static final int MAX_CONTENT = 1000;

    private final NotificationRepository notificationRepository;

    public NotificationService(NotificationRepository notificationRepository) {
        this.notificationRepository = notificationRepository;
    }

    /** 写入一条通知（与调用方处于同一事务时随事务一起提交/回滚）。 */
    @Transactional
    public void notify(Long userId, String title, String content) {
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setTitle(truncate(title, MAX_TITLE));
        notification.setContent(truncate(content, MAX_CONTENT));
        notification.setRead(false);
        notificationRepository.save(notification);
    }

    @Transactional(readOnly = true)
    public List<AuthDtos.NotificationView> listMyNotifications(Long userId) {
        return notificationRepository.findByUserIdOrderByIdDesc(userId).stream()
                .map(n -> new AuthDtos.NotificationView(n.getId(), n.getTitle(), n.getContent(), n.isRead(), n.getCreatedAt()))
                .toList();
    }

    @Transactional
    public int markAllRead(Long userId) {
        return notificationRepository.markAllRead(userId);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
