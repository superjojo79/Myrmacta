package be.myrmacta.infrastructure.persistence.promotion;

import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataUiAppRepository extends JpaRepository<UiAppJpaEntity, String> {}
