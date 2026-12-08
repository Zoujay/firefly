package firefly.artifact.dao;

import firefly.artifact.model.ArtifactRepositoryEntity;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ArtifactRepositoryDao extends JpaRepository<ArtifactRepositoryEntity, Long> {

    Optional<ArtifactRepositoryEntity> findByPublicId(String publicId);

    boolean existsByRepositoryName(String repositoryName);

    /** 删除制品库时用：先锁住这一行，再判断库里有没有制品。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ArtifactRepositoryEntity r where r.publicId = :publicId")
    Optional<ArtifactRepositoryEntity> findByPublicIdForUpdate(@Param("publicId") String publicId);
}
