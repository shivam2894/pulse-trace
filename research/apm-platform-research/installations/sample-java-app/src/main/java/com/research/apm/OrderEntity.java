package com.research.apm;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "orders")
public class OrderEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String item;
    private int quantity;
    private double amount;
    private Instant createdAt = Instant.now();

    public OrderEntity() {}

    public OrderEntity(String item, int quantity, double amount) {
        this.item = item;
        this.quantity = quantity;
        this.amount = amount;
    }

    public Long getId() { return id; }
    public String getItem() { return item; }
    public int getQuantity() { return quantity; }
    public double getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
}
