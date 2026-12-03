package com.sskings.agendai.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

interface KnownDeviceRepository extends JpaRepository<KnownDevice, KnownDevice.Key> {

    /** Do mais recente ao mais antigo (no máximo 20: lido antes de gravar o novo). */
    List<KnownDevice> findByIdUserIdOrderByLastSeenDesc(UUID userId);
}
